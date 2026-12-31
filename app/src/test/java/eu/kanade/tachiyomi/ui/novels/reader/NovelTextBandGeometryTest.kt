package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.service.NovelUnderlineStyle
import kotlin.math.abs

/**
 * Selection highlight geometry regression tests.
 *
 * The old highlight used the scaled line box (`Layout.getLineTop/getLineBottom`), so any
 * line-spacing multiplier made it cover the empty gap below the glyphs. The band must instead
 * follow the paint's glyph metrics (baseline + ascent .. baseline + descent) and, when an
 * underline is actually drawn, include the decoration's painted ink.
 */
class NovelTextBandGeometryTest {

    private val baseline = 100f

    @Test
    fun `band is the paint metrics around the baseline, not a fixed height`() {
        val band = NovelTextBandGeometry.of(
            baseline = baseline,
            ascent = -40f,
            descent = 12f,
            textSize = 40f,
            underlineStyle = NovelUnderlineStyle.NONE,
            underlineDrawn = false,
        )
        assertEquals(60f, band.top, 1e-4f)
        assertEquals(112f, band.bottom, 1e-4f)
        assertEquals(52f, band.bottom - band.top, 1e-4f)
    }

    @Test
    fun `different font metrics produce different bands at the same font size`() {
        val sans = NovelTextBandGeometry.of(baseline, -40f, 11f, 40f, NovelUnderlineStyle.NONE, false)
        val serif = NovelTextBandGeometry.of(baseline, -47f, 16f, 40f, NovelUnderlineStyle.NONE, false)
        assertEquals(60f, sans.top, 1e-4f)
        assertEquals(111f, sans.bottom, 1e-4f)
        assertEquals(53f, serif.top, 1e-4f)
        assertEquals(116f, serif.bottom, 1e-4f)
    }

    @Test
    fun `band height follows glyph scale when the font size doubles`() {
        for (size in listOf(18f, 24f, 36f, 48f, 72f)) {
            val band = NovelTextBandGeometry.of(
                baseline = baseline,
                ascent = -size * 1.2f,
                descent = size * 0.25f,
                textSize = size,
                underlineStyle = NovelUnderlineStyle.NONE,
                underlineDrawn = false,
            )
            assertEquals(size * 0.25f, band.bottom - baseline, 1e-3f)
            assertEquals(-size * 1.2f, band.top - baseline, 1e-3f)
            assertEquals(size * 1.45f, band.bottom - band.top, 1e-3f)
        }
    }

    @Test
    fun `line spacing moves the baseline but never inflates the band`() {
        // Natural line 1: top 58, baseline 103 (ascent -45, descent 13). The reader's line
        // spacing multiplies (top, bottom) while keeping baseline - top fixed.
        val naturalTop = 58
        val naturalBaseline = 103
        val naturalHeight = 58
        val ascent = -45f
        val descent = 13f
        for (mult in listOf(1f, 1.08f, 1.25f, 1.6f, 1.8f)) {
            val scaledBaseline = LineGeometry.scaledBaseline(naturalTop, naturalBaseline, mult)
            val band = NovelTextBandGeometry.of(
                baseline = scaledBaseline,
                ascent = ascent,
                descent = descent,
                textSize = 36f,
                underlineStyle = NovelUnderlineStyle.NONE,
                underlineDrawn = false,
            )
            assertEquals(58f, band.bottom - band.top, 1e-3f, "mult=$mult changed the glyph band height")
            // top = scaled line top; bottom = natural line bottom (not the scaled one)
            assertEquals(naturalTop * mult, band.top, 1e-3f)
            assertEquals(naturalTop * mult + 58f, band.bottom, 1e-3f)
            val scaledLineBottom = (naturalTop + naturalHeight) * mult
            if (mult > 1f) {
                assertTrue(
                    band.bottom < scaledLineBottom,
                    "mult=$mult: highlight bottom ${band.bottom} must stay above the scaled line bottom $scaledLineBottom",
                )
            } else {
                assertEquals(scaledLineBottom, band.bottom, 0.6f)
            }
        }
    }

    @Test
    fun `double underline extends the band beyond a tight descent`() {
        val descent = 8f
        val size = 36f
        val double = NovelTextBandGeometry.of(
            baseline,
            -42f,
            descent,
            size,
            NovelUnderlineStyle.DOUBLE,
            underlineDrawn = true,
        )
        val lowest = NovelUnderlineGeometry.lowestInkOffset(size, NovelUnderlineStyle.DOUBLE)
        assertTrue(lowest > descent, "this regression case needs the decoration to exceed descent")
        assertEquals(baseline + lowest, double.bottom, 1e-4f)
        assertTrue(double.bottom > baseline + descent)
        assertEquals(baseline - 42f, double.top, 1e-4f)
    }

    @Test
    fun `wavy underline extends the band beyond a tight descent`() {
        val descent = 8f
        val size = 36f
        val wavy = NovelTextBandGeometry.of(
            baseline,
            -42f,
            descent,
            size,
            NovelUnderlineStyle.WAVY,
            underlineDrawn = true,
        )
        val lowest = NovelUnderlineGeometry.lowestInkOffset(size, NovelUnderlineStyle.WAVY)
        assertTrue(lowest > descent)
        assertEquals(baseline + lowest, wavy.bottom, 1e-4f)
    }

    @Test
    fun `every underline style is fully contained at every tested size`() {
        for (size in listOf(12f, 18f, 24f, 36f, 48f, 72f, 96f, 144f)) {
            for (style in NovelUnderlineStyle.entries) {
                val ascent = -size * 1.15f
                val descent = size * 0.2f
                val band = NovelTextBandGeometry.of(
                    baseline = baseline,
                    ascent = ascent,
                    descent = descent,
                    textSize = size,
                    underlineStyle = style,
                    underlineDrawn = style != NovelUnderlineStyle.NONE,
                )
                assertEquals(baseline + ascent, band.top, 1e-4f, "size=$size style=$style")
                val lowest = NovelUnderlineGeometry.lowestInkOffset(size, style)
                assertTrue(
                    band.bottom >= baseline + lowest - 1e-4f,
                    "size=$size style=$style: decoration ink $lowest falls below band ${band.bottom - baseline}",
                )
                assertTrue(
                    band.bottom >= baseline + descent - 1e-4f,
                    "size=$size style=$style: glyph descent not covered",
                )
            }
        }
    }

    @Test
    fun `double underline bottom is the lower rule plus half the stroke`() {
        for (size in listOf(18f, 36f, 48f, 72f)) {
            val stroke = NovelUnderlineGeometry.strokeWidth(size)
            val gap = NovelUnderlineGeometry.rowGap(stroke, size)
            val expected = NovelUnderlineGeometry.centerOffset(size) + gap + stroke * 0.5f
            assertEquals(
                expected,
                NovelUnderlineGeometry.lowestInkOffset(size, NovelUnderlineStyle.DOUBLE),
                1e-4f,
                "size=$size",
            )
        }
    }

    @Test
    fun `underline ink is monotonic with font size for every style`() {
        for (style in NovelUnderlineStyle.entries) {
            var previous = Float.NEGATIVE_INFINITY
            for (size in 8..160 step 2) {
                val current = NovelUnderlineGeometry.lowestInkOffset(size.toFloat(), style)
                assertTrue(current >= previous, "style=$style size=$size fell from $previous to $current")
                previous = current
            }
        }
    }

    @Test
    fun `underline geometry grows with the glyph scale instead of being fixed`() {
        assertEquals(
            NovelUnderlineGeometry.strokeWidth(72f),
            NovelUnderlineGeometry.strokeWidth(36f) * 2f,
            1e-4f,
        )
        assertTrue(
            NovelUnderlineGeometry.lowestInkOffset(72f, NovelUnderlineStyle.DOUBLE) >
                NovelUnderlineGeometry.lowestInkOffset(36f, NovelUnderlineStyle.DOUBLE),
        )
        assertTrue(
            NovelUnderlineGeometry.lowestInkOffset(96f, NovelUnderlineStyle.WAVY) >
                NovelUnderlineGeometry.lowestInkOffset(48f, NovelUnderlineStyle.WAVY),
        )
    }

    @Test
    fun `a whitespace-only selection does not reserve room for an underline that is not drawn`() {
        assertFalse(NovelTextBandGeometry.hasUnderlineInk("　 \n\t\r", 0, 6))
        assertFalse(NovelTextBandGeometry.hasUnderlineInk("a b", 1, 2))
        assertFalse(NovelTextBandGeometry.hasUnderlineInk("abc", 2, 2))
        assertTrue(NovelTextBandGeometry.hasUnderlineInk("a b", 0, 1))
        assertTrue(NovelTextBandGeometry.hasUnderlineInk("你好", 0, 2))
        assertTrue(NovelTextBandGeometry.hasUnderlineInk("。", 0, 1))
        assertTrue(NovelTextBandGeometry.hasUnderlineInk("𠀀", 0, 2), "surrogate pair must be one code point")
        assertFalse(NovelTextBandGeometry.hasUnderlineInk("a \u3000b", 1, 3))
    }

    @Test
    fun `an underline with no drawn glyph does not extend the band`() {
        val noInk = NovelTextBandGeometry.of(
            baseline,
            -42f,
            9f,
            36f,
            NovelUnderlineStyle.DOUBLE,
            underlineDrawn = false,
        )
        assertEquals(baseline + 9f, noInk.bottom, 1e-4f)
    }

    @Test
    fun `measured ink only expands the band and never shrinks it`() {
        val band = NovelTextBandGeometry.of(
            baseline,
            -40f,
            10f,
            36f,
            NovelUnderlineStyle.NONE,
            underlineDrawn = false,
        )
        // Ink fully inside the metrics: the band stays exactly the metrics band.
        val inside = NovelTextBandGeometry.includeInk(band, baseline, inkTop = -36f, inkBottom = 8f)
        assertEquals(band.top, inside.top, 1e-4f)
        assertEquals(band.bottom, inside.bottom, 1e-4f)
        // A real glyph can round past the font metrics. Unioning must cover it.
        val pastBottom = NovelTextBandGeometry.includeInk(band, baseline, -36f, 11.5f)
        assertEquals(111.5f, pastBottom.bottom, 1e-4f)
        assertEquals(band.top, pastBottom.top, 1e-4f)
        val pastTop = NovelTextBandGeometry.includeInk(band, baseline, -42f, 8f)
        assertEquals(58f, pastTop.top, 1e-4f)
        assertEquals(band.bottom, pastTop.bottom, 1e-4f)
        // An empty Rect (whitespace-only slice) is not ink and cannot move the band.
        val empty = NovelTextBandGeometry.includeInk(band, baseline, 0f, 0f)
        assertEquals(band, empty)
        val emptyInside = NovelTextBandGeometry.includeInk(band, baseline, 20f, 20f)
        assertEquals(band, emptyInside)
    }

    @Test
    fun `measured ink union still contains the decoration extent`() {
        val band = NovelTextBandGeometry.of(
            baseline,
            -40f,
            10f,
            36f,
            NovelUnderlineStyle.DOUBLE,
            underlineDrawn = true,
        )
        val withInk = NovelTextBandGeometry.includeInk(band, baseline, -40f, 30f)
        assertEquals(130f, withInk.bottom, 1e-4f)
        assertTrue(
            withInk.bottom >= baseline + NovelUnderlineGeometry.lowestInkOffset(36f, NovelUnderlineStyle.DOUBLE),
        )
    }

    @Test
    fun `band arithmetic keeps float precision when moving between lines`() {
        var previous: NovelTextBand? = null
        val ascent = -44.25f
        val descent = 11.75f
        for (line in 0..10) {
            val lineBaseline = 100.5f + line * 55.5f
            val band = NovelTextBandGeometry.of(lineBaseline, ascent, descent, 36.5f, NovelUnderlineStyle.NONE, false)
            if (previous != null) {
                assertTrue(abs((band.top - previous!!.top) - 55.5f) < 1e-3f)
                assertTrue(abs((band.bottom - previous!!.bottom) - 55.5f) < 1e-3f)
            }
            previous = band
        }
    }

    // ---- 0.0.5-2：双虚线与下划线类型兼容 --------------------------------------------

    @Test
    fun `double dashed ink reaches exactly as low as the double solid pair`() {
        for (size in listOf(12f, 18f, 24f, 36f, 48f, 72f, 96f)) {
            assertEquals(
                NovelUnderlineGeometry.lowestInkOffset(size, NovelUnderlineStyle.DOUBLE),
                NovelUnderlineGeometry.lowestInkOffset(size, NovelUnderlineStyle.DOUBLE_DASHED),
                1e-5f,
                "size=$size",
            )
            assertEquals(
                NovelUnderlineGeometry.lowestInkOffset(size, NovelUnderlineStyle.DASHED),
                NovelUnderlineGeometry.lowestInkOffset(size, NovelUnderlineStyle.SINGLE),
                1e-5f,
                "size=$size",
            )
        }
    }

    @Test
    fun `double dashed band contains both dashed rules at every size`() {
        for (size in listOf(12f, 18f, 24f, 36f, 48f, 72f)) {
            val stroke = NovelUnderlineGeometry.strokeWidth(size)
            val centre = NovelUnderlineGeometry.centerOffset(size)
            val gap = NovelUnderlineGeometry.rowGap(stroke, size)
            val lowestRowBottom = centre + gap + stroke * 0.5f
            val band = NovelTextBandGeometry.of(
                baseline = baseline,
                ascent = -size * 1.15f,
                descent = size * 0.2f,
                textSize = size,
                underlineStyle = NovelUnderlineStyle.DOUBLE_DASHED,
                underlineDrawn = true,
            )
            val relativeBottom = band.bottom - baseline
            assertTrue(relativeBottom >= lowestRowBottom - 1e-4f, "size=$size")
            // The lower rule sits below the glyph descent on these metrics, so the band must
            // have been extended (not just happen to contain it).
            assertTrue(lowestRowBottom > size * 0.2f, "size=$size")
        }
    }

    @Test
    fun `underline enum keeps old persistence names and offers exactly four underlined styles`() {
        // Values already written to pref_novel_underline_style by older builds must still parse.
        assertEquals(NovelUnderlineStyle.SINGLE, NovelUnderlineStyle.valueOf("SINGLE"))
        assertEquals(NovelUnderlineStyle.DOUBLE, NovelUnderlineStyle.valueOf("DOUBLE"))
        assertEquals(NovelUnderlineStyle.DASHED, NovelUnderlineStyle.valueOf("DASHED"))
        assertEquals(NovelUnderlineStyle.WAVY, NovelUnderlineStyle.valueOf("WAVY"))
        assertEquals(NovelUnderlineStyle.NONE, NovelUnderlineStyle.valueOf("NONE"))
        assertEquals(NovelUnderlineStyle.DOUBLE_DASHED, NovelUnderlineStyle.valueOf("DOUBLE_DASHED"))

        // Four underline styles (plus None) are selectable; legacy Wavy only stays visible while
        // it is still the active saved preference.
        assertEquals(
            listOf(
                NovelUnderlineStyle.NONE,
                NovelUnderlineStyle.SINGLE,
                NovelUnderlineStyle.DOUBLE,
                NovelUnderlineStyle.DASHED,
                NovelUnderlineStyle.DOUBLE_DASHED,
            ),
            NovelUnderlineStyle.selectable,
        )
        assertEquals(NovelUnderlineStyle.selectable, NovelUnderlineStyle.optionsFor(NovelUnderlineStyle.SINGLE))
        assertEquals(
            NovelUnderlineStyle.selectable + NovelUnderlineStyle.WAVY,
            NovelUnderlineStyle.optionsFor(NovelUnderlineStyle.WAVY),
        )
        assertEquals(4, NovelUnderlineStyle.selectable.count { it != NovelUnderlineStyle.NONE })
    }

    @Test
    fun `solid and dashed classification matches the renderer contract`() {
        assertTrue(NovelUnderlineStyle.SINGLE.isSolid)
        assertTrue(NovelUnderlineStyle.DOUBLE.isSolid)
        assertFalse(NovelUnderlineStyle.DASHED.isSolid)
        assertFalse(NovelUnderlineStyle.DOUBLE_DASHED.isSolid)
        assertFalse(NovelUnderlineStyle.WAVY.isSolid)
        assertTrue(NovelUnderlineStyle.DASHED.isDashed)
        assertTrue(NovelUnderlineStyle.DOUBLE_DASHED.isDashed)
        assertFalse(NovelUnderlineStyle.DOUBLE.isDashed)
        assertFalse(NovelUnderlineStyle.NONE.isSolid)
        assertFalse(NovelUnderlineStyle.NONE.isDashed)
    }

    @Test
    fun `every underline style leaves a visible gap below the baseline`() {
        for (size in listOf(18f, 24f, 36f, 48f, 54f, 72f, 96f)) {
            val stroke = NovelUnderlineGeometry.strokeWidth(size)
            val topInkOffset = NovelUnderlineGeometry.centerOffset(size) - stroke * 0.5f
            // The old 0.17em centre offset put the top of the rule at ~0.1425em, touching the
            // bottom of CJK glyphs. The new geometry starts at least 0.22em below the baseline
            // for every style (all styles share centerOffset).
            assertTrue(
                topInkOffset >= size * 0.22f,
                "size=$size: top of underline ink at ${topInkOffset / size}em is too close to text",
            )
        }
    }

    @Test
    fun `dashed rhythm uses longer dashes with a common two to one gap`() {
        for (size in listOf(18f, 24f, 36f, 48f, 54f, 72f, 96f)) {
            val stroke = NovelUnderlineGeometry.strokeWidth(size)
            val dash = NovelUnderlineGeometry.dashLength(stroke, size)
            val gap = NovelUnderlineGeometry.dashGap(stroke, size)
            assertTrue(dash >= size * 0.30f, "size=$size: dash ${dash / size}em is too short")
            assertTrue(gap >= size * 0.15f, "size=$size: gap ${gap / size}em is too small")
            val ratio = dash / gap
            assertTrue(ratio in 1.8f..2.2f, "size=$size: dash/gap ratio $ratio is not ~2:1")
            // The horizontal dash gap is independent from the vertical double-row gap.
            assertTrue(gap < NovelUnderlineGeometry.rowGap(stroke, size) * 2f)
        }
    }

    @Test
    fun `dash count only uses full length dashes that fit the run`() {
        val dash = 10f
        val gap = 5f
        assertEquals(0, NovelUnderlineGeometry.dashCount(0f, dash, gap))
        assertEquals(0, NovelUnderlineGeometry.dashCount(20f, 0f, gap))
        assertEquals(1, NovelUnderlineGeometry.dashCount(10f, dash, gap))
        assertEquals(1, NovelUnderlineGeometry.dashCount(24.9f, dash, gap))
        assertEquals(2, NovelUnderlineGeometry.dashCount(25f, dash, gap))
        assertEquals(2, NovelUnderlineGeometry.dashCount(39.9f, dash, gap))
        assertEquals(3, NovelUnderlineGeometry.dashCount(40f, dash, gap))
        assertEquals(4, NovelUnderlineGeometry.dashCount(60f, dash, gap))
        for (width in listOf(11f, 20f, 25f, 26f, 39.9f, 40f, 100f, 543.2f)) {
            val count = NovelUnderlineGeometry.dashCount(width, dash, gap)
            val used = count * dash + (count - 1) * gap
            assertTrue(used <= width + 1e-4f, "width=$width count=$count used=$used")
            // One more full dash (plus its separating gap) cannot fit.
            assertTrue(used + dash + gap > width - 1e-4f, "width=$width count=$count used=$used")
        }
    }
}
