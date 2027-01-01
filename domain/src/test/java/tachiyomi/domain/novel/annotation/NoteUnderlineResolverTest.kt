package tachiyomi.domain.novel.annotation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.annotation.NoteUnderlineResolver.NoteSpan
import tachiyomi.domain.novel.annotation.NoteUnderlineResolver.SegmentUnderline
import tachiyomi.domain.novel.service.NovelUnderlineStyle

class NoteUnderlineResolverTest {

    private val globalColor = 0xFF112233.toInt()
    private val noteColorA = 0xFF64B5F6.toInt()
    private val noteColorB = 0xFFE57373.toInt()

    private fun assertTiling(
        runStart: Int,
        runEnd: Int,
        segments: List<SegmentUnderline>,
    ) {
        if (runStart >= runEnd) {
            assertTrue(segments.isEmpty())
            return
        }
        assertTrue(segments.isNotEmpty(), "expected non-empty segments")
        assertEquals(runStart, segments.first().startUtf16)
        assertEquals(runEnd, segments.last().endUtf16)
        for (i in segments.indices) {
            val s = segments[i]
            assertTrue(s.endUtf16 > s.startUtf16, "empty or inverted segment: $s")
            if (i > 0) {
                assertEquals(segments[i - 1].endUtf16, s.startUtf16, "gap or overlap at index $i")
                val prev = segments[i - 1]
                assertFalse(
                    prev.visible == s.visible &&
                        prev.style == s.style &&
                        prev.colorArgb == s.colorArgb,
                    "adjacent identical segments not merged: $prev / $s",
                )
            }
        }
    }

    @Test
    fun `empty or inverted run returns empty list`() {
        assertEquals(
            emptyList<SegmentUnderline>(),
            NoteUnderlineResolver.splitRunUnderline(
                10, 10, NovelUnderlineStyle.NONE, globalColor,
                listOf(NoteSpan(0, 20, noteColorA)),
            ),
        )
        assertEquals(
            emptyList<SegmentUnderline>(),
            NoteUnderlineResolver.splitRunUnderline(
                20, 10, NovelUnderlineStyle.SINGLE, globalColor, emptyList<NoteSpan>(),
            ),
        )
    }

    @Test
    fun `NONE global style draws note in its own color SINGLE and leaves rest invisible`() {
        val result = NoteUnderlineResolver.splitRunUnderline(
            runStartUtf16 = 0,
            runEndUtf16 = 20,
            globalStyle = NovelUnderlineStyle.NONE,
            globalColorArgb = globalColor,
            noteSpans = listOf(NoteSpan(5, 10, noteColorA)),
        )

        assertEquals(
            listOf(
                SegmentUnderline(0, 5, false, NovelUnderlineStyle.NONE, globalColor),
                SegmentUnderline(5, 10, true, NovelUnderlineStyle.SINGLE, noteColorA),
                SegmentUnderline(10, 20, false, NovelUnderlineStyle.NONE, globalColor),
            ),
            result,
        )
        assertTiling(0, 20, result)
    }

    @Test
    fun `NONE global style with no notes is fully invisible`() {
        val result = NoteUnderlineResolver.splitRunUnderline(
            0, 30, NovelUnderlineStyle.NONE, globalColor, emptyList<NoteSpan>(),
        )
        assertEquals(
            listOf(SegmentUnderline(0, 30, false, NovelUnderlineStyle.NONE, globalColor)),
            result,
        )
        assertTiling(0, 30, result)
    }

    @Test
    fun `four global styles keep shape on note but switch color and keep global color elsewhere`() {
        val styles = listOf(
            NovelUnderlineStyle.SINGLE,
            NovelUnderlineStyle.DOUBLE,
            NovelUnderlineStyle.DASHED,
            NovelUnderlineStyle.DOUBLE_DASHED,
        )
        for (style in styles) {
            val result = NoteUnderlineResolver.splitRunUnderline(
                runStartUtf16 = 0,
                runEndUtf16 = 30,
                globalStyle = style,
                globalColorArgb = globalColor,
                noteSpans = listOf(NoteSpan(10, 20, noteColorA)),
            )
            assertEquals(
                listOf(
                    SegmentUnderline(0, 10, true, style, globalColor),
                    SegmentUnderline(10, 20, true, style, noteColorA),
                    SegmentUnderline(20, 30, true, style, globalColor),
                ),
                result,
                "style=$style",
            )
            assertTiling(0, 30, result)
        }
    }

    @Test
    fun `WAVY non-NONE global style is also preserved on note spans`() {
        val result = NoteUnderlineResolver.splitRunUnderline(
            0, 10, NovelUnderlineStyle.WAVY, globalColor, listOf(NoteSpan(2, 8, noteColorB)),
        )
        assertEquals(
            listOf(
                SegmentUnderline(0, 2, true, NovelUnderlineStyle.WAVY, globalColor),
                SegmentUnderline(2, 8, true, NovelUnderlineStyle.WAVY, noteColorB),
                SegmentUnderline(8, 10, true, NovelUnderlineStyle.WAVY, globalColor),
            ),
            result,
        )
    }

    @Test
    fun `adjacent notes with different colors stay independent`() {
        val result = NoteUnderlineResolver.splitRunUnderline(
            0, 20, NovelUnderlineStyle.NONE, globalColor,
            listOf(
                NoteSpan(0, 10, noteColorA),
                NoteSpan(10, 20, noteColorB),
            ),
        )
        assertEquals(
            listOf(
                SegmentUnderline(0, 10, true, NovelUnderlineStyle.SINGLE, noteColorA),
                SegmentUnderline(10, 20, true, NovelUnderlineStyle.SINGLE, noteColorB),
            ),
            result,
        )
        assertTiling(0, 20, result)
    }

    @Test
    fun `adjacent notes with same color merge and same-style global tail merges`() {
        val result = NoteUnderlineResolver.splitRunUnderline(
            0, 20, NovelUnderlineStyle.NONE, globalColor,
            listOf(
                NoteSpan(0, 5, noteColorA),
                NoteSpan(5, 10, noteColorA),
            ),
        )
        assertEquals(
            listOf(
                SegmentUnderline(0, 10, true, NovelUnderlineStyle.SINGLE, noteColorA),
                SegmentUnderline(10, 20, false, NovelUnderlineStyle.NONE, globalColor),
            ),
            result,
        )
    }

    @Test
    fun `overlapping notes pick max updatedAt then max noteId and draw a single line`() {
        val older = NoteSpan(2, 18, noteColorA, noteId = "z", updatedAt = 100L)
        val newer = NoteSpan(5, 15, noteColorB, noteId = "a", updatedAt = 200L)
        val result = NoteUnderlineResolver.splitRunUnderline(
            0, 20, NovelUnderlineStyle.NONE, globalColor, listOf(newer, older),
        )
        assertEquals(
            listOf(
                SegmentUnderline(0, 2, false, NovelUnderlineStyle.NONE, globalColor),
                SegmentUnderline(2, 5, true, NovelUnderlineStyle.SINGLE, noteColorA),
                SegmentUnderline(5, 15, true, NovelUnderlineStyle.SINGLE, noteColorB),
                SegmentUnderline(15, 18, true, NovelUnderlineStyle.SINGLE, noteColorA),
                SegmentUnderline(18, 20, false, NovelUnderlineStyle.NONE, globalColor),
            ),
            result,
        )
        assertTiling(0, 20, result)

        // Same updatedAt: larger noteId ("n2" > "n1") wins.
        val tie = NoteUnderlineResolver.splitRunUnderline(
            0, 10, NovelUnderlineStyle.NONE, globalColor,
            listOf(
                NoteSpan(0, 10, noteColorA, noteId = "n1", updatedAt = 50L),
                NoteSpan(2, 8, noteColorB, noteId = "n2", updatedAt = 50L),
            ),
        )
        assertEquals(
            // [0,2) n1, [2,8) n2, [8,10) n1
            listOf(
                SegmentUnderline(0, 2, true, NovelUnderlineStyle.SINGLE, noteColorA),
                SegmentUnderline(2, 8, true, NovelUnderlineStyle.SINGLE, noteColorB),
                SegmentUnderline(8, 10, true, NovelUnderlineStyle.SINGLE, noteColorA),
            ),
            tie,
        )
    }

    @Test
    fun `invalid spans are ignored and out-of-bounds spans are clipped`() {
        val result = NoteUnderlineResolver.splitRunUnderline(
            runStartUtf16 = 100,
            runEndUtf16 = 200,
            globalStyle = NovelUnderlineStyle.NONE,
            globalColorArgb = globalColor,
            noteSpans = listOf(
                NoteSpan(50, 50, noteColorB),        // end == start, invalid
                NoteSpan(80, 30, noteColorB),        // end < start, invalid
                NoteSpan(10, 90, noteColorB),        // entirely before run
                NoteSpan(250, 300, noteColorB),      // entirely after run
                NoteSpan(-20, 130, noteColorA),      // clipped to [100, 130)
                NoteSpan(170, 999, noteColorB),      // clipped to [170, 200)
            ),
        )
        assertEquals(
            listOf(
                SegmentUnderline(100, 130, true, NovelUnderlineStyle.SINGLE, noteColorA),
                SegmentUnderline(130, 170, false, NovelUnderlineStyle.NONE, globalColor),
                SegmentUnderline(170, 200, true, NovelUnderlineStyle.SINGLE, noteColorB),
            ),
            result,
        )
        assertTiling(100, 200, result)
    }
}
