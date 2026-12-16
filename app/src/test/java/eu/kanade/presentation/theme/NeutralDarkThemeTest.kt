package eu.kanade.presentation.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.colorscheme.MonetCompatColorScheme
import eu.kanade.presentation.theme.colorscheme.NeutralLightColorScheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.max
import kotlin.math.min

/** Both neutral foundations are checked; named accents/error ink are retained and AMOLED is dark-only. */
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
    fun `light schemes use the warm neutral foundation for every preset`() {
        val expected = mapOf(
            "surface" to Color(0xFFF5F4F0), "background" to Color(0xFFF5F4F0),
            "surfaceContainerLowest" to Color(0xFFF5F4F0),
            "surfaceVariant" to Color(0xFFEFEEE9), "surfaceContainerLow" to Color(0xFFEFEEE9),
            "surfaceContainer" to Color(0xFFEFEEE9), "surfaceContainerHigh" to Color(0xFFFFFFFF),
            "surfaceContainerHighest" to Color(0xFFE9E8E3),
            "primaryContainer" to Color(0xFFE2E0DA), "secondaryContainer" to Color(0xFFE2E0DA),
            "tertiaryContainer" to Color(0xFFE2E0DA), "onSurface" to Color(0xFF242424),
            "onBackground" to Color(0xFF242424), "onSurfaceVariant" to Color(0xFF64635E),
            "onPrimaryContainer" to Color(0xFF242424), "inverseSurface" to Color(0xFF303030),
            "inverseOnSurface" to Color(0xFFF5F4F0), "outline" to Color(0xFF8B8881),
            "outlineVariant" to Color(0xFFE2E0DB), "surfaceTint" to Color(0xFF242424),
            "surfaceDim" to Color(0xFFE9E8E3), "surfaceBright" to Color(0xFFFFFFFF),
        )
        colorSchemes.forEach { (theme, source) ->
            val actual = source.toAppColorScheme(theme, false, false)
            expected.forEach { (role, value) ->
                val got = when (role) {
                    "surface" -> actual.surface
                    "background" -> actual.background
                    "surfaceContainerLowest" -> actual.surfaceContainerLowest
                    "surfaceVariant" -> actual.surfaceVariant
                    "surfaceContainerLow" -> actual.surfaceContainerLow
                    "surfaceContainer" -> actual.surfaceContainer
                    "surfaceContainerHigh" -> actual.surfaceContainerHigh
                    "surfaceContainerHighest" -> actual.surfaceContainerHighest
                    "primaryContainer" -> actual.primaryContainer
                    "secondaryContainer" -> actual.secondaryContainer
                    "tertiaryContainer" -> actual.tertiaryContainer
                    "onSurface" -> actual.onSurface
                    "onBackground" -> actual.onBackground
                    "onSurfaceVariant" -> actual.onSurfaceVariant
                    "onPrimaryContainer" -> actual.onPrimaryContainer
                    "inverseSurface" -> actual.inverseSurface
                    "inverseOnSurface" -> actual.inverseOnSurface
                    "outline" -> actual.outline
                    "outlineVariant" -> actual.outlineVariant
                    "surfaceTint" -> actual.surfaceTint
                    "surfaceDim" -> actual.surfaceDim
                    "surfaceBright" -> actual.surfaceBright
                    else -> error("unknown role")
                }
                assertEquals(value, got, "$theme day $role must use the ivory foundation")
            }
            assertTrue(isWarmNeutral(actual.surface), "$theme page must not be the old cool white")
            assertTrue(contrast(actual.onSurface, actual.surface) >= 4.5f, "$theme day body text AA")
            assertTrue(contrast(actual.onSurface, actual.surfaceContainerHigh) >= 4.5f, "$theme day card text AA")
            assertTrue(
                contrast(actual.onSurfaceVariant, actual.surfaceContainerHighest) >= 4.5f,
                "$theme day control text AA",
            )
            assertTrue(
                contrast(actual.onSurfaceVariant, actual.primaryContainer) >= 4.5f,
                "$theme day secondary text remains readable on selected fill",
            )
            assertTrue(contrast(actual.onPrimaryContainer, actual.primaryContainer) >= 4.5f, "$theme day button AA")
            assertTrue(actual.surfaceContainerHigh.luminance() > actual.surface.luminance(), "$theme raised cards")
            assertTrue(actual.surfaceContainerHighest.luminance() < actual.surface.luminance(), "$theme control well")
        }
    }

    @Test
    fun `default and monet day accents are neutral and named presets keep their authored ink`() {
        for (theme in listOf(AppTheme.DEFAULT, AppTheme.MONET)) {
            val source = if (theme ==
                AppTheme.MONET
            ) {
                MonetCompatColorScheme(Color(0xFF4F7CDD))
            } else {
                colorSchemes.getValue(theme)
            }
            val s = source.toAppColorScheme(theme, false, false)
            assertEquals(Color(0xFF242424), s.primary, "$theme default day accent")
            assertEquals(Color(0xFFFFFFFF), s.onPrimary)
            assertEquals(Color(0xFF64635E), s.secondary)
            assertEquals(Color(0xFF64635E), s.tertiary)
            assertEquals(Color(0xFFC4C1BA), s.inversePrimary)
            listOf(s.primary, s.onPrimary)
                .forEach {
                    assertTrue(it.red == it.green && it.green == it.blue, "$theme day accent leaked colour $it")
                }
            // Secondary/tertiary and inverse primary use the restrained warm ramp of the day foundation.
            listOf(s.secondary, s.onSecondary, s.tertiary, s.onTertiary, s.inversePrimary)
                .forEach { assertTrue(isWarmNeutral(it), "$theme day secondary/tertiary leaked chroma $it") }
        }
        chromatic.forEach { theme ->
            val original = colorSchemes.getValue(theme).lightScheme
            val s = colorSchemes.getValue(theme).toAppColorScheme(theme, false, false)
            assertEquals(original.primary, s.primary, "$theme day primary ink preserved")
            assertEquals(original.secondary, s.secondary, "$theme day secondary ink preserved")
            assertEquals(original.tertiary, s.tertiary, "$theme day tertiary ink preserved")
            assertEquals(original.onPrimary, s.onPrimary, "$theme day on-accent preserved")
            assertEquals(original.onSecondary, s.onSecondary, "$theme day on-secondary preserved")
            assertEquals(original.onTertiary, s.onTertiary, "$theme day on-tertiary preserved")
            assertEquals(original.inversePrimary, s.inversePrimary, "$theme day inverse-accent preserved")
            assertEquals(original.error, s.error, "$theme day error preserved")
        }
        namedThemes.forEach { theme ->
            val original = colorSchemes.getValue(theme).lightScheme
            val s = colorSchemes.getValue(theme).toAppColorScheme(theme, false, false)
            assertEquals(original.primary, s.primary, "$theme day primary ink preserved")
            assertEquals(original.secondary, s.secondary, "$theme day secondary ink preserved")
            assertEquals(original.tertiary, s.tertiary, "$theme day tertiary ink preserved")
            assertEquals(original.onPrimary, s.onPrimary, "$theme day on-accent preserved")
            assertEquals(original.inversePrimary, s.inversePrimary, "$theme day inverse-accent preserved")
            assertEquals(original.error, s.error, "$theme day error preserved")
        }
    }

    @Test
    fun `amoled never changes the day palette and dark transform stays dark-only`() {
        colorSchemes.forEach { (theme, source) ->
            var darkCalled = false
            val actual = source.getColorScheme(
                isDark = false,
                isAmoled = true,
                overrideDarkSurfaceContainers = true,
                transformLightScheme = {
                    NeutralLightColorScheme.apply(it, theme == AppTheme.DEFAULT || theme == AppTheme.MONET)
                },
                transformDarkScheme = {
                    darkCalled = true
                    it
                },
            )
            assertTrue(!darkCalled, "$theme must not route day through dark transforms")
            assertEquals(Color(0xFFF5F4F0), actual.surface, "AMOLED is dark-only")
            assertEquals(Color(0xFFF5F4F0), actual.background)
            assertEquals(Color(0xFFFFFFFF), actual.surfaceContainerHigh)
            val dark = source.toAppColorScheme(theme, true, false)
            assertEquals(Color(0xFF101010), dark.surface)
            assertTrue(dark.primary != source.lightScheme.primary, "$theme dark primary must not reuse the day accent")
            if (theme == AppTheme.DEFAULT || theme == AppTheme.MONET) {
                assertEquals(Color(0xFFE6E6E6), dark.primary, "$theme dark neutral accent")
            }
        }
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
    private fun isWarmNeutral(c: Color): Boolean = c.red >= c.green && c.green >= c.blue && c.red - c.blue <= 0.05f
    private fun argb(c: Color): String = c.toString()
    private fun contrast(a: Color, b: Color): Float {
        val x = max(a.luminance(), b.luminance()) + 0.05f
        val y = min(a.luminance(), b.luminance()) + 0.05f
        return x / y
    }
}
