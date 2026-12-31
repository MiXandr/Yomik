package eu.kanade.tachiyomi.ui.novels.reader

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.novel.service.NovelUnderlineStyle

/**
 * Device-side check of the selection band against real [StaticLayout] / [Paint] metrics.
 *
 * The JVM tests lock down the arithmetic. This test additionally proves, on the Android runtime
 * with real fonts, that:
 *  - the band is anchored to the glyph metrics rather than the scaled line box;
 *  - for every line-spacing multiplier above 1 the band bottom stays above the scaled line
 *    bottom (the old bug highlighted exactly that extra gap);
 *  - adjacent bands do not eat into the leading gap;
 *  - every real glyph ink bound (Paint.getTextBounds) stays inside the band;
 *  - underline decoration ink is included in the band.
 *
 * It does not touch app data or preferences.
 */
@RunWith(AndroidJUnit4::class)
class NovelTextBandInstrumentedTest {

    private val sample =
        "今天天气很好。我们决定出去散步，顺便买一些东西。晚上再回来继续阅读。" +
            "English words and 3.14 mix in, with more text to force real automatic line wrapping " +
            "across several lines in every font and size."

    private val fonts = listOf("", "serif", "monospace", "sans-serif-condensed")

    private fun buildLayout(family: String, textSize: Float, width: Int): Pair<StaticLayout, TextPaint> {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        paint.textSize = textSize
        paint.letterSpacing = 0.06f
        paint.typeface = if (family.isEmpty()) Typeface.DEFAULT else Typeface.create(family, Typeface.NORMAL)
        val layout = StaticLayout.Builder
            .obtain(sample, 0, sample.length, paint, width)
            .setLineSpacing(0f, 1f)
            .setIncludePad(false)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
        return layout to paint
    }

    @Test
    fun realLayoutsKeepTheBandInsideGlyphMetricsAtEveryMultiplier() {
        var checkedLines = 0
        for (family in fonts) {
            for (textSize in listOf(24f, 36f, 48f, 72f, 96f)) {
                val (layout, paint) = buildLayout(family, textSize, width = (textSize * 13).toInt())
                assertTrue("$family@$textSize must wrap: lineCount=${layout.lineCount}", layout.lineCount >= 3)
                val ink = Rect()
                for (mult in listOf(1f, 1.08f, 1.4f, 1.8f)) {
                    var previousBottom = Float.NEGATIVE_INFINITY
                    for (line in 0 until layout.lineCount) {
                        val naturalTop = layout.getLineTop(line)
                        val naturalBaseline = layout.getLineBaseline(line)
                        val baseline = LineGeometry.scaledBaseline(naturalTop, naturalBaseline, mult)
                        // The bare glyph band (no decoration) must never cover the leading gap.
                        val metricsBand = NovelTextBandGeometry.of(
                            baseline = baseline,
                            ascent = paint.ascent(),
                            descent = paint.descent(),
                            textSize = paint.textSize,
                            underlineStyle = NovelUnderlineStyle.NONE,
                            underlineDrawn = false,
                        )
                        // Real glyph ink must be inside the selected band.
                        var lineEnd = layout.getLineEnd(line)
                        while (lineEnd > layout.getLineStart(line) && sample[lineEnd - 1] == '\n') lineEnd--
                        ink.setEmpty()
                        paint.getTextBounds(sample, layout.getLineStart(line), lineEnd, ink)
                        // The production band unions the measured ink into the metrics band.
                        val band = NovelTextBandGeometry.includeInk(
                            metricsBand,
                            baseline,
                            ink.top.toFloat(),
                            ink.bottom.toFloat(),
                        )
                        if (!ink.isEmpty) {
                            assertTrue(
                                "$family@$textSize mult=$mult line=$line: ink top ${baseline + ink.top} above band ${band.top}",
                                band.top <= baseline + ink.top + 0.01f,
                            )
                            assertTrue(
                                "$family@$textSize mult=$mult line=$line: ink bottom ${baseline + ink.bottom} below band ${band.bottom}",
                                band.bottom >= baseline + ink.bottom - 0.01f,
                            )
                        }
                        // Underline ink is covered too (this may legitimately reach below the
                        // scaled line box when the decoration itself does).
                        val lowest = NovelUnderlineGeometry.lowestInkOffset(paint.textSize, NovelUnderlineStyle.DOUBLE)
                        val decorated = NovelTextBandGeometry.of(
                            baseline = baseline,
                            ascent = paint.ascent(),
                            descent = paint.descent(),
                            textSize = paint.textSize,
                            underlineStyle = NovelUnderlineStyle.DOUBLE,
                            underlineDrawn = true,
                        )
                        val decoratedWithInk = NovelTextBandGeometry.includeInk(
                            decorated,
                            baseline,
                            ink.top.toFloat(),
                            ink.bottom.toFloat(),
                        )
                        assertEquals(band.top, decoratedWithInk.top, 0.01f)
                        assertTrue(decoratedWithInk.bottom >= band.bottom - 0.01f)
                        assertTrue(decorated.bottom >= baseline + lowest - 0.01f)

                        val scaledLineTop = LineGeometry.scaledLineTop(naturalTop, mult)
                        val scaledLineBottom = LineGeometry.scaledLineTop(layout.getLineBottom(line), mult)
                        assertEquals(
                            "metrics top should hug the scaled line top",
                            scaledLineTop,
                            metricsBand.top,
                            1.01f,
                        )
                        if (mult > 1f) {
                            assertTrue(
                                "$family@$textSize mult=$mult line=$line: highlight ${band.bottom} reaches line gap bottom $scaledLineBottom",
                                band.bottom < scaledLineBottom - 0.25f,
                            )
                        }
                        // Consecutive bands must not overlap when real leading exists:
                        // any mult > 1 must leave a strictly positive unhighlighted gap. At
                        // mult=1 there is no leading gap to protect (and a serif glyph can ink
                        // a pixel past its nominal descent).
                        if (line > 0 && mult > 1f) {
                            assertTrue(
                                "$family@$textSize mult=$mult line=$line: bands overlap ($previousBottom >= ${band.top})",
                                previousBottom < band.top - 0.25f,
                            )
                        }
                        previousBottom = band.bottom
                        checkedLines++
                    }
                }
            }
        }
        assertTrue("expected a meaningful number of real lines, got $checkedLines", checkedLines > 400)
    }

    @Test
    fun realUnderlineInkForEveryStyleFitsInTheBand() {
        val (layout, paint) = buildLayout("", 36f, width = 500)
        val baseline = layout.getLineBaseline(0).toFloat()
        for (style in NovelUnderlineStyle.entries) {
            val band = NovelTextBandGeometry.of(
                baseline = baseline,
                ascent = paint.ascent(),
                descent = paint.descent(),
                textSize = paint.textSize,
                underlineStyle = style,
                underlineDrawn = true,
            )
            val lowest = NovelUnderlineGeometry.lowestInkOffset(paint.textSize, style)
            assertTrue("$style lowest=$lowest band=${band.bottom - baseline}", band.bottom >= baseline + lowest - 0.01f)
            assertEquals(baseline + paint.ascent(), band.top, 0.01f)
            assertTrue(band.bottom >= baseline + paint.descent() - 0.01f)
        }
    }
}
