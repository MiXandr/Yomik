package eu.kanade.tachiyomi.ui.novels.reader.pinyin

import eu.kanade.tachiyomi.ui.novels.reader.NovelPinyin
import eu.kanade.tachiyomi.ui.search.core.PinyinReadings
import eu.kanade.tachiyomi.ui.search.core.PreparedText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.text.Normalizer

class NovelPinyinEngineTest {

    @Test
    fun `basic single and multi syllable lookups return clean NFC tone marks`() {
        val result = NovelPinyinEngine.lookupPinyin("你好")
        assertEquals("nǐ hǎo", result.displayPinyin)
        assertTrue(result.hasHan)
        assertFalse(result.truncated)
        assertEquals(2, result.tokens.size)
        assertEquals(0, result.tokens[0].startUtf16)
        assertEquals(1, result.tokens[0].endUtf16)
        assertEquals("你", result.tokens[0].text)
        assertEquals("hǎo", result.tokens[1].syllable)
    }

    @Test
    fun `polyphonic characters resolve from context and phrases`() {
        assertEquals("háng", NovelPinyinEngine.lookupPinyin("行", contextBefore = "银").displayPinyin)
        assertEquals("xíng", NovelPinyinEngine.lookupPinyin("行", contextAfter = "走").displayPinyin)
        assertEquals("yín háng háng zhǎng", NovelPinyinEngine.lookupPinyin("银行行长").displayPinyin)
        assertEquals("jué sè", NovelPinyinEngine.lookupPinyin("角色").displayPinyin)
        assertEquals("chóng qìng", NovelPinyinEngine.lookupPinyin("重庆").displayPinyin)
        assertEquals("yīn yuè", NovelPinyinEngine.lookupPinyin("音乐").displayPinyin)
        assertEquals("jué de", NovelPinyinEngine.lookupPinyin("觉得").displayPinyin)
    }

    @Test
    fun `traditional characters are disambiguated via OpenCC but keep original token glyphs`() {
        val result = NovelPinyinEngine.lookupPinyin("銀行行長")
        assertEquals("yín háng háng zhǎng", result.displayPinyin)
        assertEquals(listOf("銀", "行", "行", "長"), result.tokens.map { it.text })
        assertEquals(listOf(0, 1, 2, 3), result.tokens.map { it.startUtf16 })
        assertEquals(listOf(1, 2, 3, 4), result.tokens.map { it.endUtf16 })
    }

    @Test
    fun `non-Han tokens carry null syllable and selection offsets are relative to text`() {
        val result = NovelPinyinEngine.lookupPinyin(
            text = "行A,",
            contextBefore = "银",
            contextAfter = "走",
        )
        assertEquals("háng", result.displayPinyin)
        assertTrue(result.hasHan)
        assertEquals(3, result.tokens.size)
        assertEquals(PinyinToken("行", 0, 1, "háng", true), result.tokens[0])
        assertEquals(PinyinToken("A", 1, 2, null, false), result.tokens[1])
        assertEquals(PinyinToken(",", 2, 3, null, false), result.tokens[2])

        val pureNonHan = NovelPinyinEngine.lookupPinyin("abc 123!", contextBefore = "银行")
        assertFalse(pureNonHan.hasHan)
        assertEquals("", pureNonHan.displayPinyin)
        assertTrue(pureNonHan.tokens.all { !it.isHan && it.syllable == null })
        assertEquals("abc 123!", pureNonHan.tokens.joinToString("") { it.text })
    }

    @Test
    fun `maxHanTokens truncates emitted Han tokens and marks truncated`() {
        val result = NovelPinyinEngine.lookupPinyin("一二三四五", maxHanTokens = 2)
        assertTrue(result.truncated)
        assertTrue(result.hasHan)
        assertEquals(2, result.tokens.size)
        assertEquals(2, result.displayPinyin.split(' ').size)
        assertEquals(listOf(0, 1), result.tokens.map { it.startUtf16 })

        val zero = NovelPinyinEngine.lookupPinyin("中文", maxHanTokens = 0)
        assertTrue(zero.truncated)
        assertTrue(zero.tokens.isEmpty())
        assertEquals("", zero.displayPinyin)

        val nonHan = NovelPinyinEngine.lookupPinyin("ok", maxHanTokens = 0)
        assertFalse(nonHan.truncated)
        assertEquals(2, nonHan.tokens.size)
    }

    @Test
    fun `long context windows are bounded without breaking selection mapping`() {
        val longBefore = "啊".repeat(127) + "𠀀" + "啊".repeat(127) // length 256, pair at 127..128
        assertEquals(256, longBefore.length)
        val result = NovelPinyinEngine.lookupPinyin("行", contextBefore = longBefore + "银", contextAfter = "长")
        assertEquals(1, result.tokens.size)
        assertEquals(0, result.tokens[0].startUtf16)
        assertEquals(1, result.tokens[0].endUtf16)
        assertEquals("行", result.tokens[0].text)
        assertEquals("háng", result.tokens[0].syllable)
    }

    @Test
    fun `supplementary plane Han code points keep surrogate pairs intact`() {
        val sup = String(Character.toChars(0x20000)) // U+20000, kMandarin hē
        val result = NovelPinyinEngine.lookupPinyin("a${sup}行")
        assertEquals(3, result.tokens.size)
        assertEquals(PinyinToken("a", 0, 1, null, false), result.tokens[0])
        assertEquals(PinyinToken(sup, 1, 3, "hē", true), result.tokens[1])
        assertEquals("行", result.tokens[2].text)
        assertEquals(3, result.tokens[2].startUtf16)
        assertEquals("hē xíng", result.displayPinyin)

        val annotated = NovelPinyin.annotate("a${sup}行")!!
        assertEquals(4, annotated.size)
        assertNull(annotated[0])
        assertEquals("hē", annotated[1])
        assertNull(annotated[2])
        assertNotNull(annotated[3])

        assertEquals("hē", NovelPinyinEngine.readingsOf(0x20000).first())
        assertEquals("he", NovelPinyinEngine.plainReadingsOf(0x20000).first())
    }

    @Test
    fun `single char all-readings API is primary first and deduplicated`() {
        val xing = NovelPinyinEngine.readingsOf('行'.code)
        assertEquals("xíng", xing.first())
        assertTrue("háng" in xing, "expected háng in $xing")
        assertEquals(xing.size, xing.toSet().size)

        val plain = NovelPinyinEngine.plainReadingsOf('行'.code)
        assertEquals("xing", plain.first())
        assertTrue("hang" in plain)
        assertTrue(plain.all { it == it.lowercase() && it.none(Char::isDigit) })

        assertEquals(emptyList<String>(), NovelPinyinEngine.readingsOf('A'.code))
        assertEquals(emptyList<String>(), NovelPinyinEngine.plainReadingsOf('A'.code))
    }

    @Test
    fun `search PinyinReadings expose v u and u-umlaut variants`() {
        val lv = PinyinReadings.of('绿')
        assertTrue(lv.contains("lv"), "expected lv in $lv")
        assertTrue(lv.contains("lü"), "expected lü in $lv")
        assertTrue(lv.contains("lu"), "expected lu in $lv")
        assertEquals(lv.size, lv.toSet().size)
        assertTrue(lv.all { s -> s == s.lowercase() && s.none { ch -> ch.isDigit() || ch in 'ā'..'ǚ' } || s == "lü" })
        assertTrue(lv.all { s -> s.none { ch -> ch in "āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜ" } })

        val nv = PinyinReadings.of('女')
        assertTrue("nv" in nv && "nu" in nv && "nü" in nv)
        assertEquals("xing", PinyinReadings.of('行').first())
        assertTrue("hang" in PinyinReadings.of('行'))
        assertTrue(PinyinReadings.of('A').isEmpty())
        assertTrue(PinyinReadings.isHan('行'))

        val prepared = PreparedText("绿女行")
        assertTrue(prepared.hasHan)
        assertTrue(prepared.pinyin.all { it in 'a'..'z' }, "flat pinyin must stay ASCII: ${prepared.pinyin}")
    }

    @Test
    fun `neutral tone and u-umlaut syllables are precomposed NFC`() {
        val result = NovelPinyinEngine.lookupPinyin("绿色女孩略微觉得便宜")
        val sylls = result.tokens.mapNotNull { it.syllable }
        assertTrue("lǜ" in sylls)
        assertTrue("nǚ" in sylls)
        assertTrue("lüè" in sylls)
        assertTrue("de" in sylls)
        assertTrue("yi" in sylls)
        for (s in sylls) {
            assertFalse(s.contains('v') || s.contains(':') || s.any { it.isDigit() })
            assertEquals(Normalizer.normalize(s, Normalizer.Form.NFC), s)
        }
    }

    @Test
    fun `NovelPinyin annotate preserves legacy non-Han and length contract`() {
        assertNull(NovelPinyin.annotate(""))
        assertNull(NovelPinyin.annotate("Hello, 123!"))
        val text = "Hello 世界!"
        val arr = NovelPinyin.annotate(text)!!
        assertEquals(text.length, arr.size)
        assertNull(arr[0])
        assertNull(arr[5])
        assertNotNull(arr[6])
        assertNotNull(arr[7])
        assertNull(arr[8])
    }

    @Test
    fun `binary table header sortedness and char records match engine API`() {
        val stream = NovelPinyinEngine::class.java.classLoader.getResourceAsStream("pinyin/pinyin_table_v1.bin")
        assertNotNull(stream)
        val bytes = stream!!.use { it.readBytes() }
        val bb = ByteBuffer.wrap(bytes) // default BIG_ENDIAN
        val magic = ByteArray(8).also { bb.get(it) }
        assertEquals("YPINv1", String(magic, 0, 6, Charsets.US_ASCII))
        assertEquals(1, bb.getInt(8))
        val syllableCount = bb.getInt(12)
        val poolOffset = bb.getInt(16)
        val charCount = bb.getInt(20)
        val cpOffset = bb.getInt(24)
        val charRecOffsetsOffset = bb.getInt(28)
        val phraseCount = bb.getInt(32)
        val phraseOffsetsOffset = bb.getInt(36)
        val maxPhraseLen = bb.getInt(40)
        assertTrue(syllableCount in 1000..4000, "syllableCount=$syllableCount")
        assertTrue(charCount >= 44000)
        assertTrue(phraseCount >= 47000)
        assertEquals(10, maxPhraseLen)
        assertTrue(bytes.size < 3 * 1024 * 1024, "binary table unexpectedly large: ${bytes.size}")

        // Syllable pool parse
        val pool = arrayOfNulls<String>(syllableCount)
        var pos = poolOffset
        for (i in 0 until syllableCount) {
            val len = bb.getShort(pos).toInt() and 0xFFFF
            pos += 2
            pool[i] = String(bytes, pos, len, Charsets.UTF_8)
            pos += len
        }

        // Ascending code points + spot-check char record first syllable == readingsOf first
        var prev = -1
        for (i in 0 until charCount) {
            val cp = bb.getInt(cpOffset + 4 * i)
            assertTrue(cp > prev, "code points must be strictly ascending")
            prev = cp
        }
        for (ch in listOf('行', '长', '女', '重', '乐')) {
            val target = ch.code
            // Binary search in file's code point table directly
            var low = 0
            var high = charCount - 1
            var foundIdx = -1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val v = bb.getInt(cpOffset + 4 * mid)
                if (v < target) low = mid + 1 else if (v > target) high = mid - 1 else { foundIdx = mid; break }
            }
            assertTrue(foundIdx >= 0)
            val recOff = bb.getInt(charRecOffsetsOffset + 4 * foundIdx)
            val count = bb.getShort(recOff).toInt() and 0xFFFF
            val sylIndices = IntArray(count) { bb.getShort(recOff + 2 + 2 * it).toInt() and 0xFFFF }
            assertEquals(sylIndices.map { pool[it] }, NovelPinyinEngine.readingsOf(target))
        }

        // Phrase offsets are inside file and phrase records ordered ascending by UTF-16 chars
        var prevPhrase: String? = null
        for (i in 0 until phraseCount) {
            val off = bb.getInt(phraseOffsetsOffset + 4 * i)
            assertTrue(off > 0 && off < bytes.size)
            val len = bytes[off].toInt() and 0xFF
            assertTrue(len in 2..maxPhraseLen)
            val chars = CharArray(len) { bb.getChar(off + 1 + 2 * it) }
            val w = String(chars)
            if (prevPhrase != null) assertTrue(prevPhrase!! < w, "phrases not sorted at $i: $prevPhrase >= $w")
            prevPhrase = w
        }
    }
}
