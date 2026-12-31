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

    @Test
    fun `meaningful CJK word range keeps the whole ICU word not just its first character`() {
        // 回归：旧 wordRangeAt 把半开候选的 last 又减了 1，ICU 的“决定”被截成“决”。
        val text = "我决定出去"
        val boundaries = intArrayOf(0, 1, 3, 5, 6)
        val range = NovelSelectionMath.wordSelectionRange(text, offset = 1, boundaries = boundaries)
        assertEquals(1 until 3, range)
        assertEquals("决定", text.substring(range.first, range.last + 1))
        // 长按“定”同样得到“决定”。
        assertEquals(1 until 3, NovelSelectionMath.wordSelectionRange(text, 2, boundaries))
        // 单字词“我”不能向右扩展成“我决”。
        assertEquals(0 until 1, NovelSelectionMath.wordSelectionRange(text, 0, boundaries))
    }

    @Test
    fun `word selection range falls back to single character for punctuation`() {
        val text = "他说。"
        val boundaries = intArrayOf(0, 1, 2, 3)
        assertEquals(2 until 3, NovelSelectionMath.wordSelectionRange(text, 2, boundaries))
    }

    @Test
    fun `word selection can never extend into the layout-only indent`() {
        // 　　北京欢迎你  → layout prefix [0,2), body [2,7).
        val text = "　　北京欢迎你"
        // Deliberately supply a boundary that starts at 0 (worst case); the body clamp wins.
        val boundaries = intArrayOf(0, 2, 4, 6, 7)
        assertEquals(2 until 4, NovelSelectionMath.wordSelectionRange(text, 2, boundaries, bodyStart = 2))
        assertEquals(2 until 4, NovelSelectionMath.wordSelectionRange(text, 3, boundaries, bodyStart = 2))
        // Even a stale offset in the prefix is clamped to the first real glyph.
        assertEquals(2 until 4, NovelSelectionMath.wordSelectionRange(text, 0, boundaries, bodyStart = 2))
        // No valid body character -> empty instead of selecting whitespace.
        assertEquals(7 until 7, NovelSelectionMath.wordSelectionRange(text, 2, boundaries, bodyStart = 7))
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

    // ---- 整句范围：覆盖给定选区（保留底层纯函数能力） ----------------------------

    private fun sentenceAroundSelection(text: String, selected: String, occurrence: Int = 0): String {
        var at = -1
        repeat(occurrence + 1) { at = text.indexOf(selected, at + 1) }
        val range = NovelSelectionMath.sentenceRangeForSelection(text, at, at + selected.length)
        return text.substring(range.first, range.last + 1)
    }

    @Test
    fun `selected word inside a sentence copies exactly the sentence example`() {
        val text = "今天的天气很好。我决定出去散步，顺便买一些东西。晚上再回来继续阅读。"
        assertEquals(
            "我决定出去散步，顺便买一些东西。",
            sentenceAroundSelection(text, "决定"),
        )
    }

    @Test
    fun `selected single pronoun copies the same complete sentence`() {
        val text = "今天的天气很好。我决定出去散步，顺便买一些东西。晚上再回来继续阅读。"
        assertEquals(
            "我决定出去散步，顺便买一些东西。",
            sentenceAroundSelection(text, "我"),
        )
    }

    @Test
    fun `sentence ending supports all six punctuation marks`() {
        val text = "第一句。第二句？第三句！Fourth? Fifth! Sixth."
        val expected = listOf("第一句。", "第二句？", "第三句！", "Fourth?", "Fifth!", "Sixth.")
        for (want in expected) {
            val at = text.indexOf(want) + 1
            val range = NovelSelectionMath.sentenceRange(text, at)
            assertEquals(want, text.substring(range.first, range.last + 1))
        }
    }

    @Test
    fun `comma enumerating comma and semicolon never end a sentence`() {
        val text = "前面有逗号，顿号、和分号；都不能截断句子，直到真正的句号。下一句。"
        assertEquals(
            "前面有逗号，顿号、和分号；都不能截断句子，直到真正的句号。",
            sentenceAroundSelection(text, "分号"),
        )
    }

    @Test
    fun `adjacent sentences without spaces are separated exactly`() {
        val text = "第一句。第二句。"
        assertEquals("第一句。", sentenceAroundSelection(text, "第一句"))
        assertEquals("第二句。", sentenceAroundSelection(text, "第二句"))
    }

    @Test
    fun `consecutive terminal punctuation stays attached to its own sentence`() {
        val text = "真的吗？！下一句。"
        assertEquals("真的吗？！", sentenceAroundSelection(text, "真的吗"))
        assertEquals("下一句。", sentenceAroundSelection(text, "下一句"))
        // 选区落在连续标点的第二个字符上，也不能把它拆成“！下一句。”
        val bang = text.indexOf("！")
        val range = NovelSelectionMath.sentenceRange(text, bang)
        assertEquals("真的吗？！", text.substring(range.first, range.last + 1))
    }

    @Test
    fun `a selection spanning two sentences covers only those two`() {
        val text = "上一句。第一句？第二句！下一句。"
        val from = text.indexOf("第一句")
        val to = text.indexOf("第二句") + "第二句".length
        val range = NovelSelectionMath.sentenceRangeForSelection(text, from, to)
        assertEquals("第一句？第二句！", text.substring(range.first, range.last + 1))
    }

    @Test
    fun `first sentence at body start and last sentence at body end`() {
        val text = "第一句。中间。最后一句"
        assertEquals("第一句。", sentenceAroundSelection(text, "第一句"))
        assertEquals("最后一句", sentenceAroundSelection(text, "最后一句"))
    }

    @Test
    fun `english decimal dot does not split a sentence`() {
        val text = "Pi is 3.14 and that is precise. Next sentence."
        assertEquals(
            "Pi is 3.14 and that is precise.",
            sentenceAroundSelection(text, "precise"),
        )
    }

    @Test
    fun `whitespace between sentences falls back to the selection not neighbors`() {
        val text = "第一句。  第二句。"
        val at = text.indexOf("  ")
        val range = NovelSelectionMath.sentenceRangeForSelection(text, at, at + 1)
        assertEquals(" ", text.substring(range.first, range.last + 1))
    }

    // ---- 触摸 x -> 字符下标（不是光标边界） --------------------------------------

    @Test
    fun `character index uses which side of the boundary the finger is on`() {
        // 边界 3 的 x=30；手指 25 在左侧字符(2)上，35 在右侧字符(3)上。
        assertEquals(2, NovelSelectionMath.characterIndexAtPosition(3, 30f, 25f, 0, 10))
        assertEquals(3, NovelSelectionMath.characterIndexAtPosition(3, 30f, 35f, 0, 10))
    }

    @Test
    fun `character index clamps at line start and line end`() {
        assertEquals(0, NovelSelectionMath.characterIndexAtPosition(0, 0f, -5f, 0, 10))
        assertEquals(0, NovelSelectionMath.characterIndexAtPosition(0, 0f, 5f, 0, 10))
        assertEquals(9, NovelSelectionMath.characterIndexAtPosition(10, 100f, 99f, 0, 10))
        assertEquals(0, NovelSelectionMath.characterIndexAtPosition(5, 50f, 20f, 0, 0))
    }

    // ---- 手柄拖动跨过另一端：拖动端点跟随手指翻转 --------------------------------

    @Test
    fun `dragging start past end swaps selection and follows finger as end handle`() {
        val before = NovelSelection(0, 3, 0, 5)
        val after = NovelSelectionDragMath.update(before, NovelSelectionHandle.START, 0, 8)
        assertEquals(NovelSelection(0, 5, 0, 8), after.selection)
        assertEquals(NovelSelectionHandle.END, after.handle)
        // 下一次继续拖动的 MOVE 应该改 8 -> 10（END），而不是去改已经变短的 start(5)。
        val continued = NovelSelectionDragMath.update(after.selection, after.handle, 0, 10)
        assertEquals(NovelSelection(0, 5, 0, 10), continued.selection)
        assertEquals(NovelSelectionHandle.END, continued.handle)
    }

    @Test
    fun `dragging end before start swaps selection and follows finger as start handle`() {
        val before = NovelSelection(0, 3, 0, 8)
        val after = NovelSelectionDragMath.update(before, NovelSelectionHandle.END, 0, 1)
        assertEquals(NovelSelection(0, 1, 0, 3), after.selection)
        assertEquals(NovelSelectionHandle.START, after.handle)
        val continued = NovelSelectionDragMath.update(after.selection, after.handle, 0, 0)
        assertEquals(NovelSelection(0, 0, 0, 3), continued.selection)
        assertEquals(NovelSelectionHandle.START, continued.handle)
    }

    @Test
    fun `dragging across segments normalizes and keeps the moved endpoint`() {
        val before = NovelSelection(1, 2, 2, 4)
        val after = NovelSelectionDragMath.update(before, NovelSelectionHandle.START, 3, 5)
        assertEquals(NovelSelection(2, 4, 3, 5), after.selection)
        assertEquals(NovelSelectionHandle.END, after.handle)
    }

    // ---- 选中态再点文字：点击位置所在整句，且不含布局前缀 ------------------------

    @Test
    fun `sentence selection is based on the tapped glyph and keeps the indent out`() {
        val raw = "今天天气很好。我决定出去散步，顺便买一些东西。晚上再回来。"
        val display = "　　$raw"
        val bodyStart = 2

        fun selectedAt(needle: String): String {
            val rawAt = raw.indexOf(needle) + needle.length / 2
            val selection = NovelSelectionMath.sentenceSelectionAt(
                segmentIndex = 7,
                display = display,
                raw = raw,
                bodyStart = bodyStart,
                displayOffset = bodyStart + rawAt,
            )!!
            assertEquals(7, selection.startSegment)
            assertEquals(7, selection.endSegment)
            assertTrue(selection.startOffset >= bodyStart)
            return display.subSequence(selection.startOffset, selection.endOffset).toString()
        }

        assertEquals("我决定出去散步，顺便买一些东西。", selectedAt("决定"))
        assertEquals("晚上再回来。", selectedAt("晚上"))
        assertEquals("今天天气很好。", selectedAt("天气"))
    }

    @Test
    fun `sentence selection at another sentence replaces rather than copies the old one`() {
        val raw = "第一句。第二句？第三句！"
        val display = "　$raw"
        val second = NovelSelectionMath.sentenceSelectionAt(0, display, raw, 1, 1 + raw.indexOf("二"))!!
        assertEquals("第二句？", display.subSequence(second.startOffset, second.endOffset).toString())
        val third = NovelSelectionMath.sentenceSelectionAt(0, display, raw, 1, 1 + raw.indexOf("三"))!!
        assertEquals("第三句！", display.subSequence(third.startOffset, third.endOffset).toString())
        // The new selection is independent of the previous object; there is no copy side effect.
        assertEquals(second, second.normalized())
        assertTrue(second != third)
    }

    @Test
    fun `sentence selection keeps terminal quotes brackets and trailing punctuation together`() {
        val text = "他说：“真的吗？！”（随后离开。）下一句。"
        fun sentenceAt(needle: String): String {
            val range = NovelSelectionMath.sentenceRange(text, text.indexOf(needle))
            return text.substring(range.first, range.last + 1)
        }
        assertEquals("他说：“真的吗？！”", sentenceAt("真的吗"))
        assertEquals("（随后离开。）", sentenceAt("随后"))
        assertEquals("下一句。", sentenceAt("下一句"))

        val mixed = "“走吧。”！他走了。"
        val first = NovelSelectionMath.sentenceRange(mixed, mixed.indexOf("走"))
        assertEquals("“走吧。”！", mixed.substring(first.first, first.last + 1))
        val second = NovelSelectionMath.sentenceRange(mixed, mixed.indexOf("他"))
        assertEquals("他走了。", mixed.substring(second.first, second.last + 1))
    }

    @Test
    fun `sentence selection rejected for layout prefix whitespace and out of range offsets`() {
        val raw = "正文。"
        val display = "　　$raw"
        assertTrue(NovelSelectionMath.sentenceSelectionAt(0, display, raw, 2, 0) == null)
        assertTrue(NovelSelectionMath.sentenceSelectionAt(0, display, raw, 2, 1) == null)
        assertTrue(NovelSelectionMath.sentenceSelectionAt(0, display, raw, 2, display.length) == null)
        assertTrue(NovelSelectionMath.sentenceSelectionAt(0, display, raw, 2, -1) == null)
        assertTrue(NovelSelectionMath.sentenceSelectionAt(0, display, "", 2, 2) == null)
    }

    // ---- 首行缩进：布局前缀不是可选文字，也不是复制内容 --------------------------

    @Test
    fun `layout prefix whitespace and control characters are not selectable glyphs`() {
        val display = "　　Hello world.\n"
        assertFalse(NovelSelectionMath.isSelectableGlyphChar(display, 0, bodyStart = 2))
        assertFalse(NovelSelectionMath.isSelectableGlyphChar(display, 1, bodyStart = 2))
        assertTrue(NovelSelectionMath.isSelectableGlyphChar(display, 2, bodyStart = 2))
        assertTrue(NovelSelectionMath.isSelectableGlyphChar(display, display.indexOf('H'), bodyStart = 2))
        assertFalse(NovelSelectionMath.isSelectableGlyphChar(display, display.indexOf(' '), bodyStart = 2))
        assertFalse(NovelSelectionMath.isSelectableGlyphChar(display, display.indexOf('\n'), bodyStart = 2))
        assertFalse(NovelSelectionMath.isSelectableGlyphChar("a\u200Bb", 1, bodyStart = 0))
        assertFalse(NovelSelectionMath.isSelectableGlyphChar("", 0, bodyStart = 0))
    }

    @Test
    fun `clipboard slices only remove the explicit layout prefix`() {
        val raw = "　　原文自带缩进。"
        val display = "　　　　$raw"
        val bodyStart = 4
        // A legal selection that starts exactly at the first body glyph.
        assertEquals(
            raw,
            NovelSelectionMath.selectedBodyText(display, bodyStart, bodyStart, display.length).toString(),
        )
        // Even a legacy/overflowing range that starts inside the layout prefix is clamped to
        // the body; the original file's own leading full-width spaces remain intact.
        assertEquals(
            raw,
            NovelSelectionMath.selectedBodyText(display, bodyStart, 0, display.length).toString(),
        )
        assertEquals(
            "原文",
            NovelSelectionMath.selectedBodyText(display, bodyStart, bodyStart + 2, bodyStart + 4).toString(),
        )
        assertTrue(NovelSelectionMath.selectedBodyText(display, bodyStart, 0, 3) == null)
    }

    // ---- 两端对齐时的真实 glyph 落点 ---------------------------------------------

    @Test
    fun `justified glyph positions include the uniform gap`() {
        val widths = floatArrayOf(10f, 10f, 10f)
        val starts = NovelGlyphGeometry.starts(lineLeft = 100f, widths = widths, step = 5f)
        assertEquals(100f, starts[0])
        assertEquals(115f, starts[1])
        assertEquals(130f, starts[2])
        assertEquals(140f, starts[3])
        assertEquals(0, NovelGlyphGeometry.charIndexAt(starts, 99f))
        assertEquals(0, NovelGlyphGeometry.charIndexAt(starts, 100f))
        assertEquals(0, NovelGlyphGeometry.charIndexAt(starts, 114.9f))
        assertEquals(1, NovelGlyphGeometry.charIndexAt(starts, 115f))
        assertEquals(1, NovelGlyphGeometry.charIndexAt(starts, 129.9f))
        assertEquals(2, NovelGlyphGeometry.charIndexAt(starts, 130f))
        assertEquals(2, NovelGlyphGeometry.charIndexAt(starts, 999f))
    }

    @Test
    fun `rightmost stretched glyph is addressed beyond the natural line right`() {
        // Natural line right = 130 (100..110, 110..120, 120..130). With 20px extra spread
        // across two gaps, the renderer draws the last glyph at 140..150 — entirely to the
        // right of Layout.getLineRight(). Hit testing must accept that drawn extent.
        val starts = NovelGlyphGeometry.starts(
            lineLeft = 100f,
            widths = floatArrayOf(10f, 10f, 10f),
            step = 10f,
        )
        val naturalLineRight = 130f
        assertTrue(starts.last() > naturalLineRight)
        assertEquals(150f, starts.last())
        assertEquals(2, NovelGlyphGeometry.charIndexAt(starts, 145f))
        assertEquals(3, NovelGlyphGeometry.nearestBoundary(starts, 149f))
    }

    @Test
    fun `justified nearest boundary maps handle drags to real glyph edges`() {
        val starts = NovelGlyphGeometry.starts(0f, floatArrayOf(10f, 10f, 10f), 5f)
        assertEquals(0, NovelGlyphGeometry.nearestBoundary(starts, -2f))
        assertEquals(0, NovelGlyphGeometry.nearestBoundary(starts, 7f))
        assertEquals(1, NovelGlyphGeometry.nearestBoundary(starts, 8f))
        assertEquals(1, NovelGlyphGeometry.nearestBoundary(starts, 22f))
        assertEquals(2, NovelGlyphGeometry.nearestBoundary(starts, 23f))
        assertEquals(3, NovelGlyphGeometry.nearestBoundary(starts, 41f))
    }

    @Test
    fun `justify stretch threshold matches the renderer half em rule`() {
        assertTrue(NovelGlyphGeometry.shouldStretch(true, 300, 0f, 250f, 50f))
        assertTrue(NovelGlyphGeometry.shouldStretch(true, 300, 0f, 274.9f, 50f))
        assertTrue(NovelGlyphGeometry.shouldStretch(true, 300, 0f, 275f, 50f))
        assertFalse(NovelGlyphGeometry.shouldStretch(true, 300, 0f, 275.1f, 50f))
        assertFalse(NovelGlyphGeometry.shouldStretch(false, 300, 0f, 100f, 50f))
        assertEquals(5f, NovelGlyphGeometry.step(extra = 10f, glyphCount = 3))
        assertEquals(10f, NovelGlyphGeometry.step(extra = 10f, glyphCount = 1))
    }

    // ---- 点击选区内文字：在旧选区上扩成整句（并集，不缩小、不吞别的句子） ------------

    private val sentenceRaw = "第一句。第二句话，继续。第三句！"
    // Layout prefixes are injected before bodyStart; sentence selection must ignore them.
    private val sentenceDisplay = "\u3000\u3000$sentenceRaw"
    private val sentenceBodyStart = 2

    // "第二句话，继续。" is raw [4, 12); "二" is raw index 5.
    private val secondSentenceStart = 4
    private val secondSentenceEnd = 12
    private val secondSentenceChar = 5

    private fun sentenceFor(displayOffset: Int): NovelSelection? = NovelSelectionMath.sentenceSelectionAt(
        segmentIndex = 0,
        display = sentenceDisplay,
        raw = sentenceRaw,
        bodyStart = sentenceBodyStart,
        displayOffset = displayOffset,
    )

    @Test
    fun `tapping inside a single glyph selection expands it to the whole sentence`() {
        // Long press selected only "二"; tapping it expands to that complete sentence.
        val charOffset = sentenceBodyStart + secondSentenceChar
        val single = NovelSelection(0, charOffset, 0, charOffset + 1)
        val sentence = sentenceFor(charOffset)!!
        val expanded = single.union(sentence)
        val expectedStart = sentenceBodyStart + secondSentenceStart
        val expectedEnd = sentenceBodyStart + secondSentenceEnd
        assertEquals(expectedStart, expanded.startOffset)
        assertEquals(expectedEnd, expanded.endOffset)
        assertEquals(sentence, expanded)
        // The prefix and the neighbouring sentences are untouched.
        assertEquals("第二句话，继续。", sentenceRaw.substring(
            expanded.startOffset - sentenceBodyStart,
            expanded.endOffset - sentenceBodyStart,
        ))
    }

    @Test
    fun `tapping an already expanded sentence keeps it unchanged`() {
        val sentence = sentenceFor(sentenceBodyStart + secondSentenceChar)!!
        assertEquals(sentence, sentence.union(sentence))
    }

    @Test
    fun `union never shrinks a manually dragged multi-sentence selection`() {
        val manual = NovelSelection(
            startSegment = 0,
            startOffset = sentenceBodyStart + 2,
            endSegment = 0,
            endOffset = sentenceBodyStart + 10,
        )
        val sentence = sentenceFor(sentenceBodyStart + secondSentenceChar)!!
        val expanded = manual.union(sentence)
        // The manual start (inside sentence 1) is kept and the partially covered sentence 2 is
        // completed to its end; no third sentence is pulled in and nothing is lost.
        assertEquals(sentenceBodyStart + 2, expanded.startOffset)
        assertEquals(sentenceBodyStart + secondSentenceEnd, expanded.endOffset)
        assertTrue(expanded.endOffset <= sentenceBodyStart + sentenceRaw.indexOf("第", secondSentenceEnd))
        assertTrue(expanded.startOffset <= manual.startOffset)
        assertTrue(expanded.endOffset >= manual.endOffset)
    }

    @Test
    fun `union spans segments when selection and sentence are in different paragraphs`() {
        val inFirstParagraph = NovelSelection(0, 3, 0, 4)
        val inSecondParagraph = NovelSelection(1, 2, 1, 5)
        val a = inFirstParagraph.union(inSecondParagraph)
        assertEquals(NovelSelection(0, 3, 1, 5), a)
        // symmetric
        assertEquals(a, inSecondParagraph.union(inFirstParagraph))
    }

    @Test
    fun `expanding a selection to its sentence does not merge neighbouring sentences`() {
        val sentence = sentenceFor(sentenceBodyStart + secondSentenceChar)!!
        val expanded = NovelSelection(0, sentence.startOffset, 0, sentence.startOffset + 1).union(sentence)
        val rawText = sentenceRaw.substring(
            expanded.startOffset - sentenceBodyStart,
            expanded.endOffset - sentenceBodyStart,
        )
        assertEquals("第二句话，继续。", rawText)
        assertFalse(rawText.contains("第三句"))
        assertFalse(rawText.contains("第一句"))
    }
}
