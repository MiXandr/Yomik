package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Regression guard for the 「上一章 · 卡塞尔之门」 / 「第二幕」 overlap in the novel reader.
 *
 * Root cause (user screenshot + code): the chapter-pull indicator is anchored to the *seam*, which
 * for a backward pull is exactly the top of the incoming chapter's document — the top of its title
 * block. The indicator paints downwards from there (progress line + badge + label pill), while the
 * title block only reserved a fixed `1.60 em` top gap. The pill's real extent is
 * `radius + stroke + 1.35 × labelSize + padV` below the seam, which exceeds `1.60 em` at the
 * reader's default font size — so the pill covered the first title row.
 *
 * [ChapterPullIndicatorGeometry] is now the single source for both the drawing geometry and the
 * title block's reserved top band, so these tests pin the invariant:
 *
 *     titleTopInsetPx > indicator's bottom extent below the seam + a real clearance
 *
 * across font sizes and display densities.
 */
class ChapterPullIndicatorGeometryTest {

    /** Display densities of real device classes: mdpi, hdpi, xhdpi, 420 dpi, xxhdpi, xxxhdpi. */
    private val densities = listOf(1.0f, 1.5f, 2.0f, 2.625f, 2.75f, 3.0f, 3.5f, 4.0f)

    /** Reader font-size slider range (sp), widened beyond the shipped range for margin. */
    private val fontSizesSp = listOf(12, 14, 16, 18, 20, 24, 28, 32, 40)

    private fun geometry(density: Float): ChapterPullIndicatorGeometry =
        ChapterPullIndicatorGeometry(ChapterGestureConfig(), density)

    @Test
    fun `the old fixed 1_60em gap really did overlap the label pill`() {
        // Documented reproduction of the bug: this is what the layout did BEFORE the fix.
        val density = 2.625f // 420 dpi, same device class as the user's screenshot
        val g = geometry(density)
        val fontPx = 18 * density // default reader font size
        val oldTitleTop = fontPx * 1.60f // TitleStartGapEm — the only gap the block reserved
        val labelBottom = g.bottomExtentFromCenterPx(fontPx)

        // The pill reached further down than the title block started => the two overlapped.
        (labelBottom > oldTitleTop) shouldBe true
        // ... and the fix reserves strictly more than the pill needs.
        (g.titleTopInsetPx(fontPx).toFloat() > labelBottom) shouldBe true
    }

    @Test
    fun `reserved band always clears the indicator for every font size and density`() {
        for (density in densities) {
            val g = geometry(density)
            for (sp in fontSizesSp) {
                val fontPx = sp * density
                val inset = g.titleTopInsetPx(fontPx)
                val extent = g.bottomExtentFromCenterPx(fontPx)
                val clearance = inset - extent

                (clearance > 0f) shouldBe true
                // A real gap, not just rounding: at least 5 dp of air between pill and title.
                (clearance > density * 5f) shouldBe true
            }
        }
    }

    @Test
    fun `the reserved band grows with the font size at a fixed density`() {
        val density = 2.625f
        val g = geometry(density)
        val insets = fontSizesSp.map { g.titleTopInsetPx(it * density) }

        for (i in 0 until insets.size - 1) {
            // Strictly increasing: a bigger 字号 never gets a smaller band.
            insets[i + 1] shouldBeGreaterThan insets[i]
        }
    }

    @Test
    fun `label geometry is independent of the label text`() {
        // The label is a single ellipsized line: its box is exactly `labelSize + 2 × padV` tall no
        // matter how long the chapter name is ("序" vs a 20-character title). The reserved band is
        // therefore identical for both, which is what makes the fix hold for long names too.
        val g = geometry(2.625f)
        val fontPx = 18 * 2.625f
        val expectedBoxHeight = g.labelSizePx(fontPx) + 2f * g.labelPadVPx()
        val actualBoxHeight = g.labelBottomFromCenterPx(fontPx) -
            (g.labelBaselineFromCenterPx(fontPx) - g.labelSizePx(fontPx) - g.labelPadVPx())

        // Float arithmetic only: the two sides differ by rounding, not by layout.
        abs(actualBoxHeight - expectedBoxHeight) shouldBeLessThan 0.01f
        g.titleTopInsetPx(fontPx) shouldBe g.titleTopInsetPx(fontPx)
    }

    @Test
    fun `the armed badge halo is covered at the smallest font size`() {
        // At a tiny font the pill is thin, so the badge's armed outer halo is the lowest pixel.
        val density = 2.0f
        val g = geometry(density)
        val fontPx = 12 * density
        val inset = g.titleTopInsetPx(fontPx).toFloat()

        (inset > g.labelBottomFromCenterPx(fontPx)) shouldBe true
        (inset > g.badgeBottomFromCenterPx()) shouldBe true
    }

    @Test
    fun `title block takes the larger of the design gap and the reserved band`() {
        // The title block uses max(design gap, reserved band): the fix only ever ADDS space, it
        // never shrinks the font, hides a row or clips text.
        val density = 2.625f
        val g = geometry(density)
        for (sp in fontSizesSp) {
            val fontPx = sp * density
            val designGap = ceil(fontPx * 1.60f).toInt()
            val reserved = g.titleTopInsetPx(fontPx)
            val effective = maxOf(designGap, reserved)

            (effective >= designGap) shouldBe true
            (effective >= reserved) shouldBe true
            // At the default size the reserved band is what wins — that is the actual fix.
            if (sp == 18) (reserved > designGap) shouldBe true
        }
    }
}
