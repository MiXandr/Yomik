package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The shared dark foundation. Accent colours identify optional themes, but they never tint
 * page, card or divider surfaces.
 *
 * These values are deliberately neutral (R == G == B). AMOLED's pure-black page is applied
 * by [BaseColorScheme.getColorScheme] after this transform; the light branch never calls it.
 * Keep the dark XML aliases in `presentation-core/src/main/res/values-night/colors.xml` in sync.
 */
internal object NeutralDarkColorScheme {
    val Page = Color(0xFF101010)
    val Lowest = Color(0xFF0E0E0E)
    val Low = Color(0xFF141414)
    val Container = Color(0xFF161616)
    val Card = Color(0xFF191919)
    val Control = Color(0xFF202020)
    val Selected = Color(0xFF303030)
    val PrimaryText = Color(0xFFE6E6E6)
    val SecondaryText = Color(0xFF999999)
    val Outline = Color(0xFF707070)
    val Divider = Color(0xFF292929)
    val SurfaceBright = Color(0xFF262626)
    val InversePrimary = Color(0xFF3D3D3D)

    /** Chromatic accents for theme presets; the Default and dynamic presets are monochrome. */
    val NeutralSecondary = Color(0xFFB3B3B3)
    val NeutralTertiary = Color(0xFF999999)

    fun apply(scheme: ColorScheme, monochromeAccents: Boolean): ColorScheme {
        val foundation = scheme.copy(
            background = Page,
            onBackground = PrimaryText,
            surface = Page,
            onSurface = PrimaryText,
            surfaceVariant = Low,
            onSurfaceVariant = SecondaryText,
            surfaceTint = PrimaryText,
            inverseSurface = PrimaryText,
            inverseOnSurface = Card,
            outline = Outline,
            outlineVariant = Divider,
            surfaceDim = Page,
            surfaceBright = SurfaceBright,
            surfaceContainerLowest = Lowest,
            surfaceContainerLow = Low,
            surfaceContainer = Container,
            surfaceContainerHigh = Card,
            surfaceContainerHighest = Control,
            // Selection tonal role belongs to the neutral control layer, not to an accent hue.
            primaryContainer = Selected,
            onPrimaryContainer = PrimaryText,
            secondaryContainer = Selected,
            onSecondaryContainer = PrimaryText,
            tertiaryContainer = Selected,
            onTertiaryContainer = PrimaryText,
        )
        if (!monochromeAccents) return foundation
        return foundation.copy(
            primary = PrimaryText,
            onPrimary = Page,
            secondary = NeutralSecondary,
            onSecondary = Page,
            tertiary = NeutralTertiary,
            onTertiary = Page,
            inversePrimary = InversePrimary,
        )
    }
}

/**
 * Runs only inside the dark branch of [BaseColorScheme.getColorScheme].
 * Kept separate so the light contrast-floor path and AMOLED's final pure-black overrides stay
 * in their original order.
 */
internal fun ColorScheme.withNeutralSurfaces(transform: (ColorScheme) -> ColorScheme): ColorScheme =
    transform(this)
