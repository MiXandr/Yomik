package eu.kanade.tachiyomi.ui.novels.reader.pinyin

import eu.kanade.tachiyomi.ui.novels.reader.NovelChineseConversion
import eu.kanade.tachiyomi.ui.novels.reader.NovelPinyinOverrides
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Unified offline Mandarin pinyin engine built from license-clean sources only:
 * Unicode Unihan (`kMandarin`, `kHanyuPinlu`, `kHanyuPinyin`; Unicode License v3)
 * and mozillazg/phrase-pinyin-data `pinyin.txt` (MIT). Neither JPinyin/pinyin4j nor
 * `large_pinyin.txt` data is used.
 *
 * Pure JVM (no Android framework classes). Data is read once into a `byte[]` plus
 * primitive offset/code-point index arrays and a small (~1.6k entry) syllable pool;
 * no per-word `HashMap<String, ...>` is constructed at runtime. Disambiguation on
 * continuous Han runs of OpenCC-simplified text uses:
 *   project [NovelPinyinOverrides] > MIT phrase forward longest match > Unihan primary.
 *
 * Binary format is documented in `tools/pinyin/generate_pinyin_table.py`; all
 * multi-byte integers are big-endian.
 */
object NovelPinyinEngine {

    private const val RESOURCE_PATH = "pinyin/pinyin_table_v1.bin"
    private const val HEADER_SIZE = 48
    private const val VERSION = 1

    /** Context characters (UTF-16 units) kept on each side of the selection. */
    private const val MAX_CONTEXT_UTF16 = 128

    private val MAGIC = byteArrayOf('Y'.code.toByte(), 'P'.code.toByte(), 'I'.code.toByte(), 'N'.code.toByte(), 'v'.code.toByte(), '1'.code.toByte(), 0, 0)

    private class PinyinTable {
        val data: ByteArray
        val pool: Array<String>
        private val plainPool: Array<String>
        private val charCount: Int
        private val charCodePoints: IntArray
        private val charRecordOffsets: IntArray
        private val phraseCount: Int
        private val phraseOffsets: IntArray
        private val maxPhraseCharLen: Int
        private val charRecordOffsetsBase: Int

        init {
            val loader = NovelPinyinEngine::class.java.classLoader
            val stream = loader?.getResourceAsStream(RESOURCE_PATH)
                ?: NovelPinyinEngine::class.java.getResourceAsStream("/$RESOURCE_PATH")
                ?: error("Missing bundled pinyin resource $RESOURCE_PATH")
            data = stream.use { it.readBytes() }
            require(data.size >= HEADER_SIZE) { "Pinyin table too small: ${data.size}" }
            for (i in MAGIC.indices) {
                require(data[i] == MAGIC[i]) { "Bad pinyin table magic" }
            }
            val header = ByteBuffer.wrap(data)
            require(header.getInt(8) == VERSION) { "Unsupported pinyin table version" }
            val syllableCount = header.getInt(12)
            val syllablePoolOffset = header.getInt(16)
            charCount = header.getInt(20)
            val charCodePointsOffset = header.getInt(24)
            charRecordOffsetsBase = header.getInt(28)
            phraseCount = header.getInt(32)
            val phraseOffsetsOffset = header.getInt(36)
            maxPhraseCharLen = header.getInt(40)

            pool = Array(syllableCount) { "" }
            var p = syllablePoolOffset
            for (i in 0 until syllableCount) {
                val len = u16(p)
                p += 2
                pool[i] = String(data, p, len, StandardCharsets.UTF_8)
                p += len
            }
            plainPool = Array(syllableCount) { stripToneMarks(pool[it]) }

            charCodePoints = IntArray(charCount)
            charRecordOffsets = IntArray(charCount)
            for (i in 0 until charCount) {
                charCodePoints[i] = header.getInt(charCodePointsOffset + 4 * i)
                charRecordOffsets[i] = header.getInt(charRecordOffsetsBase + 4 * i)
            }
            phraseOffsets = IntArray(phraseCount)
            for (i in 0 until phraseCount) {
                phraseOffsets[i] = header.getInt(phraseOffsetsOffset + 4 * i)
            }
        }

        private fun u16(offset: Int): Int =
            ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

        fun charRecordFor(codePoint: Int): Int {
            var low = 0
            var high = charCount - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val v = charCodePoints[mid]
                if (v < codePoint) {
                    low = mid + 1
                } else if (v > codePoint) {
                    high = mid - 1
                } else {
                    return charRecordOffsets[mid]
                }
            }
            return -1
        }

        fun primarySyllable(codePoint: Int): String? {
            val rec = charRecordFor(codePoint)
            return if (rec >= 0) pool[u16(rec + 2)] else null
        }

        fun toneMarkedReadings(codePoint: Int): List<String> {
            val rec = charRecordFor(codePoint)
            if (rec < 0) return emptyList()
            val count = u16(rec)
            if (count == 0) return emptyList()
            val out = ArrayList<String>(count)
            var p = rec + 2
            for (i in 0 until count) {
                out.add(pool[u16(p)])
                p += 2
            }
            return out
        }

        fun plainReadings(codePoint: Int): List<String> {
            val rec = charRecordFor(codePoint)
            if (rec < 0) return emptyList()
            val count = u16(rec)
            if (count == 0) return emptyList()
            val out = ArrayList<String>(count)
            var p = rec + 2
            for (i in 0 until count) {
                val s = plainPool[u16(p)]
                if (s.isNotEmpty() && s !in out) out.add(s)
                p += 2
            }
            return out
        }

        /**
         * Longest MIT phrase starting at [pos] within `[pos, runEnd)` in simplified text.
         * Returns the phrase record offset, or -1 when none matches.
         * Comparison is allocation-free: phrase chars sit right after the u8 length byte.
         */
        fun findLongestPhrase(simp: String, pos: Int, runEnd: Int): Int {
            var low = 0
            var high = phraseCount - 1
            var best = -1
            val qLen = minOf(maxPhraseCharLen, runEnd - pos)
            while (low <= high) {
                val mid = (low + high) ushr 1
                val off = phraseOffsets[mid]
                val pLen = data[off].toInt() and 0xFF
                val common = minOf(pLen, qLen)
                var cmp = 0
                var pb = off + 1
                var s = pos
                var i = 0
                while (i < common) {
                    val pc = ((data[pb].toInt() and 0xFF) shl 8) or (data[pb + 1].toInt() and 0xFF)
                    val sc = simp[s].code
                    if (pc != sc) {
                        cmp = pc - sc
                        break
                    }
                    pb += 2
                    s++
                    i++
                }
                if (cmp == 0) cmp = pLen - qLen
                if (cmp == 0) {
                    best = off
                    low = mid + 1
                } else if (cmp < 0) {
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            return best
        }

        /** Apply MIT phrase syllables into [out] starting at UTF-16 index [pos]. */
        fun applyPhrase(recOffset: Int, pos: Int, out: Array<String?>) {
            val len = data[recOffset].toInt() and 0xFF
            val sylBase = recOffset + 1 + 2 * len
            for (k in 0 until len) {
                out[pos + k] = pool[u16(sylBase + 2 * k)]
            }
        }
    }

    private val table: PinyinTable by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { PinyinTable() }

    /** Preloads binary table and OpenCC conversion tables. Safe to call on a worker. */
    fun warmUp() {
        NovelChineseConversion.warmUp()
        runCatching { table }
    }

    fun isHanCodePoint(codePoint: Int): Boolean =
        codePoint in 0x3400..0x4DBF ||
            codePoint in 0x4E00..0x9FFF ||
            codePoint in 0xF900..0xFAFF ||
            codePoint in 0x20000..0x2FA1F

    /** Primary tone-marked reading (kMandarin first syllable / first available). */
    fun primaryReadingOf(codePoint: Int): String? = table.primarySyllable(codePoint)

    /**
     * All tone-marked readings of [codePoint] from the binary character table:
     * kMandarin primary first, then remaining kMandarin / kHanyuPinlu / kHanyuPinyin,
     * deduplicated. Empty for code points with no Unihan Mandarin reading.
     */
    fun readingsOf(codePoint: Int): List<String> = table.toneMarkedReadings(codePoint)

    /**
     * Lowercase tone-less readings (ü kept as `ü`) of [codePoint], primary first,
     * deduplicated after tone stripping. Empty for code points without readings.
     */
    fun plainReadingsOf(codePoint: Int): List<String> = table.plainReadings(codePoint)

    /**
     * Context-aware pinyin for [text] using up to 128 UTF-16 units of surrounding context.
     *
     * Text is converted to simplified via OpenCC (length-preserving) for lookup only;
     * emitted [PinyinToken.text] and offsets refer to the original [text]. Resolution on
     * continuous Han runs: [NovelPinyinOverrides] longest match > MIT phrase longest
     * match > Unihan primary. Non-Han code points produce tokens with null syllable.
     */
    fun lookupPinyin(
        text: String,
        contextBefore: String = "",
        contextAfter: String = "",
        maxHanTokens: Int = 200,
    ): PinyinResult {
        val hasHan = containsHan(text)
        if (text.isEmpty()) {
            return PinyinResult(emptyList(), "", hasHan = false, truncated = false)
        }

        val before = tailCodePointAligned(contextBefore, MAX_CONTEXT_UTF16)
        val after = headCodePointAligned(contextAfter, MAX_CONTEXT_UTF16)
        val originalCombined = before + text + after
        val selStart = before.length
        val selEnd = selStart + text.length

        val simp = NovelChineseConversion.toSimplified(originalCombined)
        val syllables = computeSyllables(simp)

        val limit = maxHanTokens.coerceAtLeast(0)
        val tokens = ArrayList<PinyinToken>(minOf(text.length, 256))
        val display = StringBuilder()
        var i = selStart
        var hanCount = 0
        var truncated = false
        while (i < selEnd) {
            val cp = Character.codePointAt(originalCombined, i)
            val step = Character.charCount(cp)
            val end = minOf(i + step, selEnd)
            val han = isHanCodePoint(cp)
            if (han) {
                if (hanCount >= limit) {
                    truncated = true
                    break
                }
                hanCount++
            }
            val syl = syllables[i]
            val relStart = i - selStart
            val relEnd = end - selStart
            tokens.add(
                PinyinToken(
                    text = text.substring(relStart, relEnd),
                    startUtf16 = relStart,
                    endUtf16 = relEnd,
                    syllable = syl,
                    isHan = han,
                ),
            )
            if (syl != null) {
                if (display.isNotEmpty()) display.append(' ')
                display.append(syl)
            }
            i = end
        }
        return PinyinResult(tokens, display.toString(), hasHan, truncated)
    }

    private fun computeSyllables(simp: String): Array<String?> {
        val out = arrayOfNulls<String>(simp.length)
        var i = 0
        val n = simp.length
        while (i < n) {
            val cp = Character.codePointAt(simp, i)
            if (!isHanCodePoint(cp)) {
                i += Character.charCount(cp)
                continue
            }
            val runStart = i
            var runEnd = i + Character.charCount(cp)
            while (runEnd < n) {
                val next = Character.codePointAt(simp, runEnd)
                if (!isHanCodePoint(next)) break
                runEnd += Character.charCount(next)
            }

            var pos = runStart
            while (pos < runEnd) {
                val posCp = Character.codePointAt(simp, pos)
                val step = Character.charCount(posCp)
                if (step != 1) {
                    // Supplementary Han: phrases and overrides are BMP-only.
                    out[pos] = table.primarySyllable(posCp)
                    pos += step
                    continue
                }

                var matched = false
                val maxOv = minOf(NovelPinyinOverrides.maxPhraseLength, runEnd - pos)
                for (len in maxOv downTo 2) {
                    val ov = NovelPinyinOverrides.phrases[simp.substring(pos, pos + len)]
                    if (ov != null && ov.size == len) {
                        for (k in 0 until len) out[pos + k] = ov[k]
                        pos += len
                        matched = true
                        break
                    }
                }
                if (matched) continue

                val phraseRec = table.findLongestPhrase(simp, pos, runEnd)
                if (phraseRec >= 0) {
                    val pLen = table.data[phraseRec].toInt() and 0xFF
                    table.applyPhrase(phraseRec, pos, out)
                    pos += pLen
                    continue
                }

                out[pos] = table.primarySyllable(posCp)
                pos += 1
            }
            i = runEnd
        }
        return out
    }

    private fun containsHan(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (isHanCodePoint(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun tailCodePointAligned(value: String, maxUnits: Int): String {
        if (value.length <= maxUnits) return value
        var start = value.length - maxUnits
        if (start < value.length && Character.isLowSurrogate(value[start])) start++
        return value.substring(start)
    }

    private fun headCodePointAligned(value: String, maxUnits: Int): String {
        if (value.length <= maxUnits) return value
        var end = maxUnits
        if (end < value.length && Character.isLowSurrogate(value[end])) end--
        return value.substring(0, end)
    }

    private fun stripToneMarks(s: String): String {
        return buildString(s.length) {
            for (c in s) {
                append(
                    when (c) {
                        'ā', 'á', 'ǎ', 'à' -> 'a'
                        'ē', 'é', 'ě', 'è' -> 'e'
                        'ī', 'í', 'ǐ', 'ì' -> 'i'
                        'ō', 'ó', 'ǒ', 'ò' -> 'o'
                        'ū', 'ú', 'ǔ', 'ù' -> 'u'
                        'ǖ', 'ǘ', 'ǚ', 'ǜ' -> 'ü'
                        else -> c
                    },
                )
            }
        }
    }
}
