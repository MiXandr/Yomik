package eu.kanade.presentation.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.max
import kotlin.math.min

/** The Reading center palette is theme-owned, readable in both modes and stays dark/light aware. */
class ReadingCenterColorsTest {
    private val dark = readingCenterColors(isDark = true, isAmoled = false)
    private val light = readingCenterColors(isDark = false, isAmoled = false)

    @Test
    fun `premium dark foundation is near black with restrained readable accents`() {
        assertEquals(Color(0xFF0C0D0F), dark.page)
        assertEquals(Color(0xFF151619), dark.card)
        assertEquals(Color(0xFF1C1E22), dark.raised)
        assertEquals(Color(0xFFF0EFEA), dark.textPrimary)
        assertEquals(Color(0xFFA1A3A9), dark.textSecondary)
        assertEquals(Color(0xFFB8C9F5), dark.blue)
        assertEquals(Color(0xFFD9B8D7), dark.mauve)

        assertTrue(contrast(dark.textPrimary, dark.card) >= 4.5f, "primary ink AA")
        assertTrue(contrast(dark.textSecondary, dark.card) >= 4.5f, "secondary ink AA")
        assertTrue(contrast(dark.blue, dark.card) >= 4.5f, "blue data ink AA")
        assertTrue(contrast(dark.mauve, dark.card) >= 4.5f, "mauve data ink AA")
        // Gradient ends are large graphical areas, so hold the 3:1 non-text contrast floor.
        assertTrue(contrast(dark.blueSoft, dark.card) >= 3f, "blue gradient bottom")
        assertTrue(contrast(dark.mauveSoft, dark.card) >= 3f, "mauve gradient bottom")
        assertTrue(contrast(dark.heatLow, dark.card) >= 3f, "lowest active heat step is visible")
        assertTrue(dark.blue.luminance() > dark.blueSoft.luminance(), "bar gradient gets quieter down")
        assertTrue(dark.mauve.luminance() > dark.mauveSoft.luminance(), "mauve gradient gets quieter down")
        assertTrue(dark.heatHigh.luminance() > dark.heatLow.luminance(), "more activity is brighter")
        assertTrue(dark.heatLow.luminance() > dark.heatEmpty.luminance(), "active differs from empty")
        assertTrue(contrast(dark.heatEmpty, dark.card) < 1.3f, "empty heat cells stay quiet")
    }

    @Test
    fun `light uses its own deeper data inks on warm ivory rather than dark neon values`() {
        assertEquals(Color(0xFFF5F4F0), light.page)
        assertEquals(Color(0xFFFFFFFF), light.card)
        assertNotEquals(dark.blue, light.blue)
        assertNotEquals(dark.mauve, light.mauve)
        assertTrue(light.blue.luminance() < light.blueSoft.luminance())
        assertTrue(light.mauve.luminance() < light.mauveSoft.luminance())
        assertTrue(light.heatHigh.luminance() < light.heatLow.luminance(), "active cells get deeper on light")
        assertTrue(light.heatLow.luminance() < light.heatEmpty.luminance())

        assertTrue(contrast(light.textPrimary, light.card) >= 4.5f, "primary ink AA")
        assertTrue(contrast(light.textSecondary, light.card) >= 4.5f, "secondary ink AA")
        assertTrue(contrast(light.blue, light.card) >= 4.5f, "blue legend text AA")
        assertTrue(contrast(light.mauve, light.card) >= 4.5f, "mauve legend text AA")
        assertTrue(contrast(light.blueSoft, light.card) >= 3f, "blue gradient bottom")
        assertTrue(contrast(light.mauveSoft, light.card) >= 3f, "mauve gradient bottom")
        assertTrue(contrast(light.heatLow, light.card) >= 3f, "lowest active heat step stays visible")
        assertTrue(contrast(light.heatEmpty, light.card) < 1.4f, "empty heat cells stay quiet")
    }

    @Test
    fun `text and number emphasis descend in contrast without making labels compete`() {
        assertTrue(contrast(dark.textPrimary, dark.card) > contrast(dark.textEmphasis, dark.card))
        assertTrue(contrast(dark.textEmphasis, dark.card) > contrast(dark.textSecondary, dark.card))
        assertTrue(contrast(dark.textSecondary, dark.card) > contrast(dark.textMuted, dark.card))
        assertTrue(contrast(light.textPrimary, light.card) > contrast(light.textEmphasis, light.card))
        assertTrue(contrast(light.textEmphasis, light.card) > contrast(light.textSecondary, light.card))
        assertTrue(contrast(light.textSecondary, light.card) > contrast(light.textMuted, light.card))
    }

    @Test
    fun `amoled remains a dark-only refinement and day mode never receives it`() {
        val amoled = readingCenterColors(isDark = true, isAmoled = true)
        assertEquals(Color.Black, amoled.page)
        assertNotEquals(amoled.card, dark.card)
        assertEquals(dark.blue, amoled.blue, "data semantics stay identical in AMOLED")
        assertEquals(dark.mauve, amoled.mauve)
        assertEquals(light, readingCenterColors(isDark = false, isAmoled = true))
    }

    private fun contrast(a: Color, b: Color): Float {
        val higher = max(a.luminance(), b.luminance()) + 0.05f
        val lower = min(a.luminance(), b.luminance()) + 0.05f
        return higher / lower
    }
}
