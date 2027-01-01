package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 选区 display → raw 投影、code point 边界与 `contextText` 硬不变量的纯 JVM 测试。 */
class NovelSelectionProjectionTest {

    private fun input(
        index: Int,
        raw: String,
        prefixLen: Int = 4,
        selectable: Boolean = true,
    ): SegmentRawInput = SegmentRawInput(
        segmentIndex = index,
        rawText = raw,
        bodyStart = prefixLen,
        displayLength = prefixLen + raw.length,
        selectable = selectable,
    )

    @Test
    fun `raw slice formula subtracts bodyStart and skips absorbed or empty segments`() {
        val r0 = "第一段原文内容"
        val r2 = "第三段被选中部分"
        val inputs = mapOf(
            0 to input(0, r0, prefixLen = 4),
            // index 1: absorbed heading placeholder (natural == null)
            1 to input(1, "被吸收标题", prefixLen = 0, selectable = false),
            2 to input(2, r2, prefixLen = 2),
            // index 3: empty raw body
            3 to input(3, "", prefixLen = 0),
        )
        val sel = NovelSelection(
            startSegment = 0,
            startOffset = 4 + 3, // after 3 raw chars in segment 0
            endSegment = 3,
            endOffset = 5,
        )
        val slices = NovelSelectionRawProjection.projectSlices(sel) { inputs[it] }
        assertEquals(2, slices.size)
        assertEquals(SegmentRawSlice(0, 3, r0.length, r0.substring(3)), slices[0])
        assertEquals(SegmentRawSlice(2, 0, r2.length, r2), slices[1])

        val ctx = NovelSelectionRawProjection.buildContextProjection(slices) { inputs[it] }
        assertEquals(r0.substring(3) + "\n" + r2, ctx.selectedRawText)
        assertEquals(
            ctx.selectedRawText,
            ctx.contextText.substring(ctx.selectionStartInContext, ctx.selectionEndInContext),
        )
    }

    @Test
    fun `middle segments select full body without layout prefix`() {
        val r1 = "中间段正文"
        val r2 = "末段正文"
        val inputs = mapOf(
            1 to input(1, r1, prefixLen = 6),
            2 to input(2, r2, prefixLen = 2),
        )
        val sel = NovelSelection(1, 6 + 1, 2, 2 + 2)
        val slices = NovelSelectionRawProjection.projectSlices(sel) { inputs[it] }
        assertEquals(listOf("间段正文", r2.substring(0, 2)), slices.map { it.text })
        assertEquals(listOf(1, 0), slices.map { it.rawStart })
        assertEquals(1, slices[0].rawStart)
        assertEquals(2, slices[1].rawEnd)
    }

    @Test
    fun `context window invariant holds at start and end of paragraph and around surrogate pairs`() {
        val emoji = "😀" // surrogate pair: 2 UTF-16 units
        val raw = buildString {
            append(emoji.repeat(80)) // 160 UTF-16 units
            append("汉字测试文本")
            append(emoji.repeat(80))
        }
        val inputs = mapOf(0 to input(0, raw, prefixLen = 4))

        // Selection starting right at raw[0] and at various offsets around emoji boundaries.
        val candidates = listOf(
            0 until 1,
            1 until 4,
            159 until 162,
            160 until 163,
            raw.length - 3 until raw.length,
            200 until 240,
        )
        for (range in candidates) {
            val sel = NovelSelection(0, 4 + range.first, 0, 4 + range.last + 1)
            val slices = NovelSelectionRawProjection.projectSlices(sel) { inputs[it] }
            val ctx = NovelSelectionRawProjection.buildContextProjection(slices) { inputs[it] }
            assertEquals(
                ctx.selectedRawText,
                ctx.contextText.substring(ctx.selectionStartInContext, ctx.selectionEndInContext),
                "invariant failed for range=$range",
            )
            assertTrue(ctx.selectionStartInContext >= 0)
            assertTrue(ctx.selectionEndInContext <= ctx.contextText.length)
            // contextBefore / contextAfter must never start or end with an unpaired surrogate.
            assertFalse(ctx.contextBefore.firstOrNull()?.let { Character.isLowSurrogate(it) } ?: false)
            assertFalse(ctx.contextAfter.lastOrNull()?.let { Character.isHighSurrogate(it) } ?: false)
            assertTrue(ctx.contextBefore.length <= 64)
            assertTrue(ctx.contextAfter.length <= 64)
        }
    }

    @Test
    fun `multi paragraph context window exact substring invariant holds`() {
        val raws = listOf(
            "第一段……" + "a".repeat(200),
            "第二段包含😀表情与汉字内容",
            "第三段结尾" + "b".repeat(200),
        ).mapIndexed { i, raw -> i to input(i, raw, prefixLen = 4) }.toMap()

        val sel = NovelSelection(0, 4 + 5, 2, 4 + 4)
        val slices = NovelSelectionRawProjection.projectSlices(sel) { raws[it] }
        assertEquals(3, slices.size)
        val ctx = NovelSelectionRawProjection.buildContextProjection(slices) { raws[it] }
        assertEquals(ctx.selectedRawText, ctx.contextText.substring(ctx.selectionStartInContext, ctx.selectionEndInContext))
        assertTrue(ctx.selectedRawText.contains("\n"))
        assertTrue(ctx.contextBefore.length <= 64)
        assertTrue(ctx.contextAfter.length <= 64)
    }

    @Test
    fun `empty or fully skipped selections produce no slices and null context quote`() {
        val inputs = mapOf(0 to input(0, "正文", prefixLen = 4, selectable = false))
        assertTrue(NovelSelectionRawProjection.projectSlices(NovelSelection(0, 4, 0, 6)) { inputs[it] }.isEmpty())
        assertTrue(NovelSelectionRawProjection.projectSlices(NovelSelection(0, 5, 0, 5)) { inputs[it] }.isEmpty())
        val emptyCtx = NovelSelectionRawProjection.buildContextProjection(emptyList()) { inputs[it] }
        assertEquals("", emptyCtx.selectedRawText)
        assertEquals(0, emptyCtx.selectionStartInContext)
        assertEquals(0, emptyCtx.selectionEndInContext)
    }

    @Test
    fun `code point snapping never splits surrogate pairs`() {
        val s = "a😀b" // indices: 0='a', 1=high, 2=low, 3='b', length=4
        assertEquals(0, NovelSelectionRawProjection.snapStartToCodePoint(s, 0))
        assertEquals(1, NovelSelectionRawProjection.snapStartToCodePoint(s, 1))
        assertEquals(3, NovelSelectionRawProjection.snapStartToCodePoint(s, 2))
        assertEquals(4, NovelSelectionRawProjection.snapStartToCodePoint(s, 4))

        assertEquals(0, NovelSelectionRawProjection.snapEndToCodePoint(s, 0))
        assertEquals(1, NovelSelectionRawProjection.snapEndToCodePoint(s, 2))
        assertEquals(3, NovelSelectionRawProjection.snapEndToCodePoint(s, 3))
        assertEquals(4, NovelSelectionRawProjection.snapEndToCodePoint(s, 4))

        assertEquals("ab", NovelSelectionRawProjection.takeLastUnitsSafe("😀ab", 3))
        assertEquals("a", NovelSelectionRawProjection.takeFirstUnitsSafe("a😀", 2))
        assertEquals("a😀", NovelSelectionRawProjection.takeFirstUnitsSafe("a😀b", 3))
    }

    @Test
    fun `quoteTail only non empty when quote exceeds 2048 and sha256 is lowercase hex`() {
        val short = "短引文"
        assertEquals("", NovelSelectionRawProjection.quoteTailFor(short))
        val long = "a".repeat(2100) + "尾"
        val tail = NovelSelectionRawProjection.quoteTailFor(long)
        assertEquals(long.takeLast(128), tail)
        assertEquals(128, tail.length)

        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            NovelSelectionRawProjection.sha256Hex("abc"),
        )
        assertEquals(64, NovelSelectionRawProjection.sha256Hex("").length)
    }

    @Test
    fun `opaque highlight blend keeps alpha 255 and respects background tone`() {
        val onWhite = NovelSelectionRawProjection.blendOpaqueHighlight(0xFFFFFFFF.toInt(), 0xFFFFE066.toInt())
        val onBlack = NovelSelectionRawProjection.blendOpaqueHighlight(0xFF000000.toInt(), 0xFFFFE066.toInt())
        assertEquals(0xFF, (onWhite ushr 24) and 0xFF)
        assertEquals(0xFF, (onBlack ushr 24) and 0xFF)
        // On dark background the blended result stays dark enough for white body text.
        val blueOnBlack = NovelSelectionRawProjection.blendOpaqueHighlight(0xFF000000.toInt(), 0xFF0000FF.toInt())
        val blueChannel = blueOnBlack and 0xFF
        assertTrue(blueChannel in 60..110, "expected pre-blended blue channel, got $blueChannel")
    }
}
