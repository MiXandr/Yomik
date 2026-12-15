package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [NovelSelectionMath] 的单测（0.0.2 需求 5）。
 *
 * 覆盖需求里点名的三类最容易出错的场景：**中文分词、标点符号、中英文混排**。
 * 这里不依赖 Android 的 `Layout` / ICU —— 分词边界作为参数传入，
 * 因此单测里用的是手工构造的边界，生产代码传 ICU 的真实边界，跑的是同一段逻辑。
 */
class NovelTextSelectionTest {

    // ---- 词边界（中文分词） ----------------------------------------------------

    @Test
    fun `picks the whole CJK word containing the offset`() {
        // "我爱北京天安门" → 我 / 爱 / 北京 / 天安门
        val text = "我爱北京天安门"
        val boundaries = intArrayOf(0, 1, 2, 4, 7)
        assertEquals(2 until 4, NovelSelectionMath.wordRangeFromBoundaries(text.length, 2, boundaries))
        assertEquals(2 until 4, NovelSelectionMath.wordRangeFromBoundaries(text.length, 3, boundaries))
        assertEquals(4 until 7, NovelSelectionMath.wordRangeFromBoundaries(text.length, 5, boundaries))
    }

    @Test
    fun `offset on a word end still belongs to that word`() {
        // 点在段尾之后（offset == length）时夹到最后一个字符，仍返回最后一个词。
        val text = "我爱北京天安门"
        val boundaries = intArrayOf(0, 1, 2, 4, 7)
        assertEquals(4 until 7, NovelSelectionMath.wordRangeFromBoundaries(text.length, 7, boundaries))
        assertEquals(4 until 7, NovelSelectionMath.wordRangeFromBoundaries(text.length, 99, boundaries))
    }

    @Test
    fun `falls back to a single character when boundaries are unusable`() {
        val text = "汉字"
        assertEquals(0 until 1, NovelSelectionMath.wordRangeFromBoundaries(text.length, 0, IntArray(0)))
        assertEquals(1 until 2, NovelSelectionMath.wordRangeFromBoundaries(text.length, 1, IntArray(0)))
        // 越界偏移必须被夹住，不能抛异常（长按落在段尾之外时会走到这里）。
        assertEquals(1 until 2, NovelSelectionMath.wordRangeFromBoundaries(text.length, 99, IntArray(0)))
    }

    @Test
    fun `punctuation-only word is not meaningful so callers fall back to one character`() {
        val text = "他说。"
        val boundaries = intArrayOf(0, 1, 2, 3)
        val word = NovelSelectionMath.wordRangeFromBoundaries(text.length, 2, boundaries)
        assertEquals(2 until 3, word)
        assertFalse(NovelSelectionMath.isMeaningfulWord(text, word))
        // 真正的词仍然有意义。
        assertTrue(NovelSelectionMath.isMeaningfulWord(text, 0 until 1))
    }

    @Test
    fun `mixed CJK and English text splits on both sides`() {
        // "中文 English 混排" → 中文 / (空格) / English / (空格) / 混排
        val text = "中文 English 混排"
        val boundaries = intArrayOf(0, 2, 3, 10, 11, 13)
        assertEquals(3 until 10, NovelSelectionMath.wordRangeFromBoundaries(text.length, 5, boundaries))
        assertEquals(0 until 2, NovelSelectionMath.wordRangeFromBoundaries(text.length, 1, boundaries))
        assertEquals(11 until 13, NovelSelectionMath.wordRangeFromBoundaries(text.length, 12, boundaries))
    }

    // ---- 整句 ------------------------------------------------------------------

    @Test
    fun `sentence includes its terminating punctuation`() {
        val text = "第一句话。第二句话！第三句话？"
        assertEquals(0 until 5, NovelSelectionMath.sentenceRange(text, 2))
        assertEquals(5 until 10, NovelSelectionMath.sentenceRange(text, 7))
        assertEquals(10 until 15, NovelSelectionMath.sentenceRange(text, 12))
    }

    @Test
    fun `sentence keeps trailing closing quotes`() {
        val text = "他说：「走吧。」然后他离开了。"
        val range = NovelSelectionMath.sentenceRange(text, 5)
        assertEquals("他说：「走吧。」", text.substring(range.first, range.last + 1))
    }

    @Test
    fun `sentence with english punctuation and mixed text`() {
        val text = "Hello world. 你好世界！Mixed text here."
        val en = NovelSelectionMath.sentenceRange(text, 3)
        assertEquals("Hello world.", text.substring(en.first, en.last + 1))
        val cn = NovelSelectionMath.sentenceRange(text, 14)
        assertEquals("你好世界！", text.substring(cn.first, cn.last + 1))
    }

    @Test
    fun `whole paragraph is one sentence when it has no terminator`() {
        val text = "这一整段没有任何句末标点"
        val range = NovelSelectionMath.sentenceRange(text, 3)
        assertEquals(0 until text.length, range)
    }

    @Test
    fun `sentence trims leading whitespace but keeps the text`() {
        val text = "  　　缩进后的正文。下一句。"
        val range = NovelSelectionMath.sentenceRange(text, 8)
        val picked = text.substring(range.first, range.last + 1)
        assertEquals("缩进后的正文。", picked)
    }

    @Test
    fun `empty text yields empty range instead of crashing`() {
        assertEquals(0 until 0, NovelSelectionMath.sentenceRange("", 0))
        assertEquals(0 until 0, NovelSelectionMath.sentenceRange("", 99))
    }

    // ---- 范围归一化 -------------------------------------------------------------

    @Test
    fun `reversed drag direction is normalised`() {
        val selection = NovelSelection(startSegment = 3, startOffset = 5, endSegment = 1, endOffset = 2)
        val n = selection.normalized()
        assertEquals(1, n.startSegment)
        assertEquals(2, n.startOffset)
        assertEquals(3, n.endSegment)
        assertEquals(5, n.endOffset)
    }

    @Test
    fun `rangeIn returns the per-segment slice`() {
        val selection = NovelSelection(1, 4, 3, 2)
        assertEquals(4 until Int.MAX_VALUE, selection.rangeIn(1))
        assertEquals(0 until Int.MAX_VALUE, selection.rangeIn(2))
        assertEquals(0 until 2, selection.rangeIn(3))
        assertEquals(null, selection.rangeIn(0))
        assertEquals(null, selection.rangeIn(4))
    }

    @Test
    fun `same segment selection is a proper sub range`() {
        val selection = NovelSelection(2, 3, 2, 9)
        assertEquals(3 until 9, selection.rangeIn(2))
        assertFalse(selection.isEmpty)
        assertTrue(NovelSelection(2, 3, 2, 3).isEmpty)
    }

    // ---- 复制文本 ---------------------------------------------------------------

    @Test
    fun `copy text joins paragraphs with newlines and drops empties`() {
        val copied = NovelSelectionMath.copyText(listOf("第一段。", "  ", "第二段。"))
        assertEquals("第一段。\n第二段。", copied)
    }

    @Test
    fun `clamp range never returns an inverted or out-of-bounds range`() {
        assertEquals(2 until 5, NovelSelectionMath.clampRange(5, 2, 10))
        assertEquals(0 until 10, NovelSelectionMath.clampRange(-3, 99, 10))
        assertEquals(0 until 0, NovelSelectionMath.clampRange(1, 4, 0))
    }
}
