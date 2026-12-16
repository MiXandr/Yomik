package eu.kanade.presentation.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.colorscheme.MonetCompatColorScheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.max
import kotlin.math.min

/** Dark surfaces are neutral steps, preset accents are retained, and light stays untouched. */
class NeutralDarkThemeTest {
    private val namedThemes = AppTheme.entries.filter { it in colorSchemes && it != AppTheme.DEFAULT }
    private val chromatic = listOf(
        AppTheme.CATPPUCCIN, AppTheme.TOKYONIGHT, AppTheme.GREEN_APPLE, AppTheme.LAVENDER, AppTheme.NORD,
        AppTheme.STRAWBERRY_DAIQUIRI, AppTheme.TAKO, AppTheme.TEALTURQUOISE, AppTheme.TIDAL_WAVE, AppTheme.YOTSUBA,
    )

    @Test
    fun `all dark schemes share neutral surfaces without the old blue grey`() {
        assertEquals(13, namedThemes.size, "every selectable named preset must be covered")
        colorSchemes.forEach { (theme, source) ->
            val s = source.toAppColorScheme(theme, true, false)
            assertTrue(isNeutral(s.surface), "$theme surface contains hue ${argb(s.surface)}")
            assertTrue(isNeutral(s.background), "$theme background contains hue")
            assertEquals(Color(0xFF101010), s.surface, "$theme page")
            assertEquals(s.background, s.surface, "$theme page/background should agree")
            listOf(s.primaryContainer, s.secondaryContainer, s.tertiaryContainer).forEach {
                assertTrue(isNeutral(it), "$theme accent container ${argb(it)}")
                assertEquals(Color(0xFF303030), it, "$theme selected container")
            }
            listOf(
                s.surfaceContainerLowest, s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh,
                s.surfaceContainerHighest, s.surfaceVariant, s.surfaceTint, s.outline, s.outlineVariant,
                s.onSurface, s.onSurfaceVariant, s.onPrimaryContainer,
            ).forEach { assertTrue(isNeutral(it), "$theme role ${argb(it)} must not carry hue") }
            assertNotEquals(Color(0xFF202125), s.surfaceVariant, "$theme still using the old blue-grey")
            assertNotEquals(Color(0xFF202125), s.surfaceContainerHighest, "$theme still using the old blue-grey")
            assertTrue(
                s.primaryContainer.luminance() < s.primary.luminance(),
                "$theme filled accent should be quieter than accent ink",
            )
            assertTrue(contrast(s.onSurface, s.surface) >= 4.5f, "$theme readable body text")
            assertTrue(contrast(s.onPrimaryContainer, s.primaryContainer) >= 4.5f, "$theme readable button label")
        }
    }

    @Test
    fun `default and monet dark accents are neutral while presets keep their accent ink`() {
        for (theme in listOf(AppTheme.DEFAULT, AppTheme.MONET)) {
            val source = if (theme ==
                AppTheme.MONET
            ) {
                MonetCompatColorScheme(Color(0xFF4F7CDD))
            } else {
                colorSchemes.getValue(theme)
            }
            val s = source.toAppColorScheme(theme, true, false)
            listOf(s.primary, s.secondary, s.tertiary, s.onPrimary, s.inversePrimary).forEach {
                assertTrue(isNeutral(it), "$theme dynamic/default accent leaked ${argb(it)}")
            }
            assertEquals(Color(0xFFE6E6E6), s.primary)
        }
        chromatic.forEach { theme ->
            val original = colorSchemes.getValue(theme).darkScheme
            val s = colorSchemes.getValue(theme).toAppColorScheme(theme, true, false)
            assertEquals(original.primary, s.primary, "$theme must keep primary ink")
            assertEquals(original.secondary, s.secondary, "$theme must keep secondary ink")
            assertEquals(original.tertiary, s.tertiary, "$theme must keep tertiary ink")
            assertEquals(original.onPrimary, s.onPrimary, "$theme must keep on-accent")
            assertEquals(original.inversePrimary, s.inversePrimary, "$theme must keep inverse accent")
            assertEquals(original.error, s.error, "$theme must keep error semantics")
            assertTrue(
                !isNeutral(s.primary) || !isNeutral(s.secondary) || !isNeutral(s.tertiary),
                "$theme lost its identity",
            )
        }
    }

    @Test
    fun `light path is untouched and dark transform is not called`() {
        colorSchemes.forEach { (theme, source) ->
            var called = false
            val actual = source.getColorScheme(
                isDark = false,
                isAmoled = false,
                overrideDarkSurfaceContainers = true,
                transformDarkScheme = {
                    called = true
                    it
                },
            )
            assertTrue(!called, "$theme light scheme must not be transformed")
            val expected = source.lightScheme
            assertEquals(expected.primary, actual.primary)
            assertEquals(expected.surface, actual.surface)
            assertEquals(expected.background, actual.background)
            assertEquals(expected.primaryContainer, actual.primaryContainer)
        }
        val actual = colorSchemes.getValue(AppTheme.DEFAULT).toAppColorScheme(AppTheme.DEFAULT, false, true)
        assertEquals(
            colorSchemes.getValue(AppTheme.DEFAULT).lightScheme.surface,
            actual.surface,
            "AMOLED must not change light",
        )
    }

    @Test
    fun `amoled overrides page after the neutral transform`() {
        for ((theme, source) in colorSchemes) {
            val normal = source.toAppColorScheme(theme, true, true)
            assertEquals(Color.Black, normal.surface)
            assertEquals(Color.Black, normal.background)
            assertEquals(Color.White, normal.onSurface)
            assertEquals(Color.White, normal.onBackground)
            assertTrue(normal.surfaceContainerHighest != Color.Black, "raised controls retain a step")
        }
        val dynamic = MonetCompatColorScheme(Color(0xFF118833)).toAppColorScheme(AppTheme.MONET, true, true)
        assertEquals(Color.Black, dynamic.surface)
        assertTrue(isNeutral(dynamic.primary), "AMOLED dynamic accents stay neutral")
        assertEquals(Color(0xFF161616), dynamic.surfaceContainer, "Monet AMOLED container override is unchanged")
        assertTrue(
            dynamic.surfaceContainer.luminance() < dynamic.surfaceContainerHighest.luminance(),
            "AMOLED container steps remain ordered",
        )
    }

    private fun isNeutral(c: Color): Boolean = c.red == c.green && c.green == c.blue
    private fun argb(c: Color): String = c.toString()
    private fun contrast(a: Color, b: Color): Float {
        val x = max(a.luminance(), b.luminance()) + 0.05f
        val y = min(a.luminance(), b.luminance()) + 0.05f
        return x / y
    }
}
