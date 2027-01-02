package eu.kanade.tachiyomi.ui.novels.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.novel.service.NovelUnderlineStyle
import java.io.File

/**
 * Regression tests for underline vertical placement: an underline must belong visually to its own
 * line and never crowd (or become closer to) the next line's characters.
 */
class UnderlineGapPlacementTest {

    private val underlinedStyles = listOf(
        NovelUnderlineStyle.SINGLE,
        NovelUnderlineStyle.DASHED,
        NovelUnderlineStyle.DOUBLE,
        NovelUnderlineStyle.DOUBLE_DASHED,
        NovelUnderlineStyle.WAVY,
    )

    private fun readRepo(rel: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val f = File(dir, rel)
            if (f.exists()) return f.readText()
            dir = dir.parentFile
        }
        error("Repo file not found: $rel")
    }

    @Test
    fun `tight line spacing never crowds the next line and leaves bottom gap at least top gap`() {
        // Real emulator measurement at S~45px: own glyph ink bottom ~3.8px below baseline, next line
        // glyph ink top ~18.8px below baseline (15px whitespace between lines).
        val size = 45f
        val ownBottom = 3.8f
        val nextTop = 18.8f
        for (style in underlinedStyles) {
            val p = NovelUnderlineGeometry.placement(size, style, ownBottom, nextTop)
            val gapAbove = p.highestInk - ownBottom
            val gapBelow = nextTop - p.lowestInk
            assertTrue(gapAbove > 0.5f, "$style top ink ${p.highestInk} touches own glyphs bottom $ownBottom")
            assertTrue(gapBelow > 0.5f, "$style bottom ink ${p.lowestInk} crowds next line top $nextTop")
            assertTrue(gapBelow >= gapAbove - 0.05f, "$style gapBelow $gapBelow smaller than gapAbove $gapAbove")
        }
    }

    @Test
    fun `wide line spacing keeps underline anchored near its own line`() {
        val size = 40f
        for (style in underlinedStyles) {
            val p = NovelUnderlineGeometry.placement(size, style, 3f, 90f)
            assertEquals(NovelUnderlineGeometry.centerOffset(size), p.center, 1e-4f)
        }
    }

    @Test
    fun `tight feasible corridors never overlap glyphs on either side`() {
        val size = 40f
        for (nextTop in listOf(14f, 16f, 18f, 20f)) {
            for (style in underlinedStyles) {
                val p = NovelUnderlineGeometry.placement(size, style, 3f, nextTop)
                assertTrue(p.highestInk > 3.0f, "style=$style nextTop=$nextTop topInk=${p.highestInk}")
                assertTrue(p.lowestInk < nextTop, "style=$style nextTop=$nextTop lowInk=${p.lowestInk}")
            }
        }
    }

    @Test
    fun `renderer band and hit test share placement helper`() {
        val src = readRepo("app/src/main/java/eu/kanade/tachiyomi/ui/novels/reader/NovelPagedView.kt")
        assertTrue(src.contains("underlineLinePlacement(seg, layout, line, part.style)"))
        assertTrue(src.contains("underlineLinePlacement(seg, layout, line, seg.underlineStyle).lowestInk"))
        assertTrue(src.contains("underlineLinePlacement(seg, layout, line, hitStyle).center"))
    }
}
