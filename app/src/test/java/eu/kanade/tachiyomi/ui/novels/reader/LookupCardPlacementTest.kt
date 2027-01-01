package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [LookupCardPlacement] 纯定位单测：下方优先 → 上方 → 安全区夹紧、水平夹紧与选区移动跟随。 */
class LookupCardPlacementTest {

    private val vw = 1080
    private val vh = 2400
    private val cardW = 520
    private val cardH = 360
    private val safeTop = 90
    private val safeBottom = 2280
    private val margin = 24
    private val gap = 16

    private fun place(sel: NovelSelectionBounds, ch: Int = cardH, cw: Int = cardW) =
        LookupCardPlacement.place(
            selection = sel,
            cardWidth = cw,
            cardHeight = ch,
            viewportWidth = vw,
            viewportHeight = vh,
            safeTop = safeTop,
            safeBottom = safeBottom,
            edgeMargin = margin,
            gap = gap,
        )

    @Test
    fun `below has room so card goes below selection with gap`() {
        val pos = place(NovelSelectionBounds(300f, 600f, 500f, 680f))
        assertEquals(LookupPlacement.BELOW, pos.placement)
        assertEquals(680 + gap, pos.y)
        assertEquals(400 - cardW / 2, pos.x)
        assertFalse(pos.overlapsSelection)
    }

    @Test
    fun `below lacks space so card flips above selection`() {
        // bottom=2050 -> belowY=2066, +360=2426 > safeBottom 2280; above fits.
        val pos = place(NovelSelectionBounds(300f, 1950f, 500f, 2050f))
        assertEquals(LookupPlacement.ABOVE, pos.placement)
        assertEquals(1950 - gap - cardH, pos.y)
        assertFalse(pos.overlapsSelection)
        assertTrue(pos.y >= safeTop)
    }

    @Test
    fun `below insufficient and above also insufficient clamps into safe area and picks larger side`() {
        // Small safe viewport 400..1400, card 600 tall. Selection near bottom: above has more space.
        val tallCard = 600
        val upperSpace = LookupCardPlacement.place(
            selection = NovelSelectionBounds(100f, 760f, 400f, 1120f),
            cardWidth = cardW,
            cardHeight = tallCard,
            viewportWidth = vw,
            viewportHeight = 1500,
            safeTop = 400,
            safeBottom = 1400,
            edgeMargin = margin,
            gap = gap,
        )
        assertEquals(LookupPlacement.FALLBACK, upperSpace.placement)
        assertTrue(upperSpace.y >= 400, "y=${upperSpace.y} should be >= safeTop")
        assertTrue(upperSpace.y + tallCard <= 1400, "bottom=${upperSpace.y + tallCard} should be <= safeBottom")
        assertEquals(400, upperSpace.y)

        // Selection near top: below has more space -> card hugs lower safe edge.
        val lowerSpace = LookupCardPlacement.place(
            selection = NovelSelectionBounds(100f, 440f, 400f, 790f),
            cardWidth = cardW,
            cardHeight = tallCard,
            viewportWidth = vw,
            viewportHeight = 1500,
            safeTop = 400,
            safeBottom = 1400,
            edgeMargin = margin,
            gap = gap,
        )
        assertEquals(LookupPlacement.FALLBACK, lowerSpace.placement)
        assertEquals(1400 - tallCard, lowerSpace.y)
        assertTrue(lowerSpace.x >= margin && lowerSpace.x + cardW <= vw - margin)
    }

    @Test
    fun `card taller than safe area still keeps y inside safe top`() {
        val pos = place(NovelSelectionBounds(100f, 300f, 300f, 2200f), ch = 3000)
        assertEquals(safeTop, pos.y)
        assertTrue(pos.x >= margin && pos.x + cardW <= vw - margin)
    }

    @Test
    fun `selection touching left and right screen edges clamps x inside horizontal safe margins`() {
        val leftPos = place(NovelSelectionBounds(0f, 600f, 24f, 650f))
        assertEquals(margin, leftPos.x)
        assertTrue(leftPos.x + cardW <= vw - margin)

        val rightPos = place(NovelSelectionBounds(1050f, 600f, 1080f, 650f))
        assertEquals(vw - margin - cardW, rightPos.x)
        assertTrue(rightPos.x >= margin)

        // Full-width selection wider than viewport cannot push card out of margins either.
        val fullPos = place(NovelSelectionBounds(0f, 600f, 1080f, 650f))
        assertEquals((1080 - cardW) / 2, fullPos.x)
    }

    @Test
    fun `moving selection bounds updates card position instead of reusing stale placement`() {
        val first = place(NovelSelectionBounds(200f, 500f, 360f, 560f))
        val moved = place(NovelSelectionBounds(600f, 1200f, 820f, 1260f))
        assertTrue(first.x != moved.x || first.y != moved.y)
        assertEquals(1260f + gap, moved.y.toFloat(), 0.01f)
        assertEquals(LookupPlacement.BELOW, moved.placement)

        // Same call site, selection scrolled out of bottom -> flips above at the new location.
        val afterScroll = place(NovelSelectionBounds(200f, 2100f, 360f, 2180f))
        assertEquals(LookupPlacement.ABOVE, afterScroll.placement)
        assertEquals(2100 - gap - cardH, afterScroll.y)
    }
}
