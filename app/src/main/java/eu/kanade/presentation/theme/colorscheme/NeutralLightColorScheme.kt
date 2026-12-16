package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The warm-neutral counterpart to [NeutralDarkColorScheme].
 *
 * Dark: page #101010, card #191919, controls #202020, selection #303030.
 * Light: page #F5F4F0, card #FFFFFF, controls #E9E8E3, selection #E2E0DA.
 *
 * Both palettes use the same semantic role mapping. Default/Monet are fully neutral in both
 * modes; named presets keep their own accent ink and error colours, but never tint a page,
 * card, dialog, menu or filled control. Neutral here means a single shared warm/cool ramp per
 * theme, not literally zero chroma: the light ramp is deliberately ivory rather than blue-white.
 *
 * Keep the day XML aliases in `presentation-core/src/main/res/values/colors*.xml` in sync.
 */
internal object NeutralLightColorScheme {
    val Page: Color get() = palette.page
    val Lowest: Color get() = palette.lowest
    val Low: Color get() = palette.low
    val Container: Color get() = palette.container
    val Card: Color get() = palette.card
    val Control: Color get() = palette.control
    val Selected: Color get() = palette.selected
    val PrimaryText: Color get() = palette.primaryText
    val SecondaryText: Color get() = palette.secondaryText
    val Outline: Color get() = palette.outline
    val Divider: Color get() = palette.divider
    val SurfaceBright: Color get() = palette.bright
    val SurfaceDim: Color get() = palette.dim
    val InverseSurface: Color get() = palette.inverseSurface
    val InverseOnSurface: Color get() = palette.inverseOnSurface
    val NeutralSecondary: Color = Color(0xFF666560)
    val NeutralTertiary: Color = Color(0xFF666560)
    val InversePrimary: Color = Color(0xFFC4C1BA)

    private val palette = NeutralPalette(
        page = Color(0xFFF5F4F0),
        lowest = Color(0xFFF5F4F0),
        low = Color(0xFFEFEEE9),
        container = Color(0xFFEFEEE9),
        card = Color(0xFFFFFFFF),
        control = Color(0xFFE9E8E3),
        selected = Color(0xFFE2E0DA),
        primaryText = Color(0xFF242424),
        secondaryText = Color(0xFF666560),
        outline = Color(0xFF8B8881),
        divider = Color(0xFFE2E0DB),
        surfaceTint = Color(0xFF242424),
        bright = Color(0xFFFFFFFF),
        dim = Color(0xFFE9E8E3),
        inverseSurface = Color(0xFF303030),
        inverseOnSurface = Color(0xFFF5F4F0),
    )

    fun apply(scheme: ColorScheme, monochromeAccents: Boolean): ColorScheme {
        val foundation = scheme.withNeutralFoundation(palette)
        if (!monochromeAccents) return foundation
        return foundation.copy(
            primary = PrimaryText,
            onPrimary = Card,
            secondary = NeutralSecondary,
            onSecondary = Card,
            tertiary = NeutralTertiary,
            onTertiary = Card,
            inversePrimary = InversePrimary,
        )
    }
}
