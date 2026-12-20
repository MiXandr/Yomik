package eu.kanade.tachiyomi.ui.search.core

import net.sourceforge.pinyin4j.PinyinHelper
import net.sourceforge.pinyin4j.format.HanyuPinyinCaseType
import net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat
import net.sourceforge.pinyin4j.format.HanyuPinyinToneType
import net.sourceforge.pinyin4j.format.HanyuPinyinVCharType
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-character pinyin readings, cached process-wide.
 *
 * Only the (small) character -> readings lookup is cached here; the per-document index is built
 * once when the search index snapshot is assembled, never per keystroke.
 */
object PinyinReadings {

    private val cache = ConcurrentHashMap<Char, List<String>>()

    private val format = HanyuPinyinOutputFormat().apply {
        caseType = HanyuPinyinCaseType.LOWERCASE
        toneType = HanyuPinyinToneType.WITHOUT_TONE
        vCharType = HanyuPinyinVCharType.WITH_V
    }

    fun isHan(c: Char): Boolean {
        val code = c.code
        return code in 0x4E00..0x9FFF ||
            code in 0x3400..0x4DBF ||
            code in 0xF900..0xFAFF ||
            code in 0x20000..0x2FA1F
    }

    /** All Hanyu Pinyin readings of [c], lowercase and without tones. Empty for non-Han chars. */
    fun of(c: Char): List<String> {
        if (!isHan(c)) return emptyList()
        return cache.getOrPut(c) { load(c) }
    }

    private fun load(c: Char): List<String> {
        val raw = try {
            PinyinHelper.toHanyuPinyinStringArray(c, format)?.toList().orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        if (raw.isEmpty()) return emptyList()
        // Deduplicate and add the common "v"/"u" spelling variants of ü (lv <-> lu, nv <-> nu).
        val out = LinkedHashSet<String>()
        for (reading in raw) {
            val r = reading.lowercase()
            if (r.isEmpty()) continue
            out += r
            if ('v' in r) out += r.replace('v', 'u')
        }
        return out.toList()
    }

    /** Test/benchmark helper: how many characters have been resolved so far. */
    internal fun cachedCharCount(): Int = cache.size
}

/**
 * A text prepared once for matching: folded for direct comparison, plus a pinyin index that
 * maps every pinyin character back to its original character.
 *
 * Folding is length preserving (full-width ASCII -> half-width, ASCII uppercase -> lowercase) so
 * offsets in [folded] are valid offsets in [original].
 */
class PreparedText(val original: String) {

    val folded: String

    /** Pinyin readings per original character; `null` for characters that cannot start a pinyin match. */
    val readings: Array<List<String>?>?

    /** Concatenated primary readings (ASCII letters/digits kept literally). */
    val pinyin: String

    /** For every index in [pinyin]: the original character index that produced it. */
    val pinyinOwner: IntArray

    /** `true` at every pinyin offset where a new syllable starts, and at `pinyin.length`. */
    val pinyinBoundary: BooleanArray

    /** First letter of every character's primary reading (ASCII letters/digits kept literally). */
    val initials: String

    val initialsOwner: IntArray

    /** `true` at every initials offset where a new character starts, and at `initials.length`. */
    val initialsBoundary: BooleanArray

    /** Whether the text contains at least one Han character (pinyin matching only makes sense then). */
    val hasHan: Boolean

    init {
        val src = original
        val sbFold = StringBuilder(src.length)
        for (c in src) sbFold.append(SearchText.foldChar(c))
        folded = sbFold.toString()

        val rs = arrayOfNulls<List<String>>(src.length)
        val pSb = StringBuilder(src.length * 4)
        val pOwner = ArrayList<Int>(src.length * 4)
        // Offsets (in the pinyin / initials string) where a new syllable starts. Converted to a
        // BooleanArray indexed by string offset after the loop, so boundary[offset] can be
        // queried directly.
        val pBoundaryOffsets = ArrayList<Int>(src.length + 1)
        val iSb = StringBuilder(src.length)
        val iOwner = ArrayList<Int>(src.length)
        val iBoundaryOffsets = ArrayList<Int>(src.length + 1)
        var han = false

        fun appendSyllable(syllable: String, owner: Int, initial: Char) {
            pBoundaryOffsets.add(pSb.length)
            pSb.append(syllable)
            repeat(syllable.length) { pOwner.add(owner) }
            iBoundaryOffsets.add(iSb.length)
            iSb.append(initial)
            iOwner.add(owner)
        }

        for (i in src.indices) {
            val c = src[i]
            val foldedChar = SearchText.foldChar(c)
            if (foldedChar in 'a'..'z' || foldedChar in '0'..'9') {
                val s = foldedChar.toString()
                rs[i] = listOf(s)
                appendSyllable(s, i, foldedChar)
                continue
            }
            val list = PinyinReadings.of(c)
            if (list.isEmpty()) continue
            han = true
            rs[i] = list
            val primary = list[0]
            appendSyllable(primary, i, primary[0])
        }
        // End boundary of the last syllable.
        pBoundaryOffsets.add(pSb.length)
        iBoundaryOffsets.add(iSb.length)
        val pBoundary = BooleanArray(pSb.length + 1)
        for (offset in pBoundaryOffsets) pBoundary[offset] = true
        val iBoundary = BooleanArray(iSb.length + 1)
        for (offset in iBoundaryOffsets) iBoundary[offset] = true

        hasHan = han
        readings = if (han) rs else null
        pinyin = pSb.toString()
        pinyinOwner = pOwner.toIntArray()
        pinyinBoundary = pBoundary
        initials = iSb.toString()
        initialsOwner = iOwner.toIntArray()
        initialsBoundary = iBoundary
    }

    companion object {
        /** Cheap cache key used by callers that want to reuse a prepared title. */
        fun prepare(text: String): PreparedText = PreparedText(text)
    }
}

/** Character folding and query normalisation shared by every matcher path. */
object SearchText {

    /**
     * Folds one character for comparison only: full-width ASCII becomes half-width and ASCII
     * letters become lowercase. Length is preserved 1:1 so folded offsets stay valid in the
     * original text.
     */
    fun foldChar(c: Char): Char = when {
        c in '\uFF10'..'\uFF19' -> '0' + (c - '\uFF10')
        c in '\uFF21'..'\uFF3A' -> 'a' + (c - '\uFF21')
        c in '\uFF41'..'\uFF5A' -> 'a' + (c - '\uFF41')
        c in 'A'..'Z' -> c + 32
        else -> c
    }

    fun fold(s: String): String {
        var needs = false
        for (c in s) {
            if (foldChar(c) != c) {
                needs = true
                break
            }
        }
        if (!needs) return s
        val out = CharArray(s.length)
        for (i in s.indices) out[i] = foldChar(s[i])
        return String(out)
    }

    /** Trimmed, folded, whitespace-collapsed query. Blank queries normalise to the empty string. */
    fun normalizeQuery(raw: String): String {
        val sb = StringBuilder(raw.length)
        var pendingSpace = false
        for (c in raw) {
            val f = foldChar(c)
            if (f.isWhitespace()) {
                if (sb.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.append(f)
            }
        }
        return sb.toString()
    }

    /** `true` when [s] is only ASCII letters/digits (a candidate pinyin query). */
    fun isAsciiAlnum(s: String): Boolean {
        if (s.isEmpty()) return false
        for (c in s) if (c !in 'a'..'z' && c !in '0'..'9') return false
        return true
    }
}
