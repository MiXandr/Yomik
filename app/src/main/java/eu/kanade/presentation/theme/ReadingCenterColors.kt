package eu.kanade.presentation.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Theme-owned colours for the Reading center analytics surface.
 *
 * These are deliberately separate from the app-wide accent roles. Reading data has its own
 * meaning: ice blue is manga/active time, mauve is novel time, and neutral steps describe empty
 * values and structure. Keeping the palette here means the stats card, weekly chart, heat strip
 * and comparison bar can never drift into unrelated shades.
 *
 * Dark uses the near-black Premium Dark foundation. Light is a separate warm-ivory palette with
 * deeper steel-blue/mauve data inks so the same hierarchy stays legible on a light card. In
 * particular, do not copy the dark highlight hex values into the light palette.
 */
@Immutable
data class ReadingCenterColors(
    val page: Color,
    val card: Color,
    val raised: Color,
    val cardTop: Color,
    val cardBottom: Color,
    val cardEdgeTop: Color,
    val cardEdgeBottom: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val textEmphasis: Color,
    val blue: Color,
    val blueSoft: Color,
    val mauve: Color,
    val mauveSoft: Color,
    val barEmpty: Color,
    val track: Color,
    val heatEmpty: Color,
    val heatLow: Color,
    val heatHigh: Color,
    val sheen: Color,
) {
    companion object {
        internal val Dark = ReadingCenterColors(
            page = Color(0xFF0C0D0F),
            card = Color(0xFF151619),
            raised = Color(0xFF1C1E22),
            cardTop = Color(0xFF17181B),
            cardBottom = Color(0xFF131417),
            cardEdgeTop = Color(0xFF303238),
            cardEdgeBottom = Color(0xFF1C1E22),
            // A full-strength #303238 divider cuts the card in two; this is the quiet version.
            divider = Color(0x80303238),
            textPrimary = Color(0xFFF0EFEA),
            textSecondary = Color(0xFFA1A3A9),
            textMuted = Color(0xFF62656D),
            textEmphasis = Color(0xFFE7E5DF),
            blue = Color(0xFFB8C9F5),
            blueSoft = Color(0xFF7F94B7),
            mauve = Color(0xFFD9B8D7),
            mauveSoft = Color(0xFF9E7DA0),
            barEmpty = Color(0xFF2B2E34),
            track = Color(0xFF24262B),
            heatEmpty = Color(0xFF23262C),
            heatLow = Color(0xFF516684),
            heatHigh = Color(0xFFB8C9F5),
            sheen = Color(0x38FFFFFF),
        )

        internal val Amoled = Dark.copy(
            page = Color.Black,
            card = Color(0xFF101114),
            raised = Color(0xFF181A1E),
            cardTop = Color(0xFF121317),
            cardBottom = Color(0xFF0D0E11),
            cardEdgeTop = Color(0xFF2B2E35),
            cardEdgeBottom = Color(0xFF15171B),
            divider = Color(0x802B2E35),
            barEmpty = Color(0xFF26292F),
            track = Color(0xFF1F2227),
            heatEmpty = Color(0xFF1D2026),
        )

        /**
         * A warm-ivory counterpart, not a copy of the dark palette. Active data gets *darker*
         * here (more contrast on white) while inactive cells stay quiet and warm-grey.
         */
        internal val Light = ReadingCenterColors(
            page = Color(0xFFF5F4F0),
            card = Color(0xFFFFFFFF),
            raised = Color(0xFFECE8E1),
            cardTop = Color(0xFFFFFFFF),
            cardBottom = Color(0xFFFCFBF8),
            cardEdgeTop = Color(0xFFFFFFFF),
            cardEdgeBottom = Color(0xFFE4E0D8),
            divider = Color(0xFFE2DED7),
            textPrimary = Color(0xFF242424),
            textSecondary = Color(0xFF64635E),
            textMuted = Color(0xFF8A8780),
            textEmphasis = Color(0xFF3E3D3A),
            blue = Color(0xFF36557F),
            blueSoft = Color(0xFF607CA2),
            mauve = Color(0xFF724A6C),
            mauveSoft = Color(0xFF976D89),
            barEmpty = Color(0xFFD5D2CB),
            track = Color(0xFFE1DDD6),
            heatEmpty = Color(0xFFE7E3DB),
            heatLow = Color(0xFF7C94B6),
            heatHigh = Color(0xFF36557F),
            sheen = Color(0x4DFFFFFF),
        )
    }
}

/** Set once by `TachiyomiTheme`; components scoped to Reading center read this palette. */
val LocalReadingCenterColors = staticCompositionLocalOf { ReadingCenterColors.Light }

internal fun readingCenterColors(isDark: Boolean, isAmoled: Boolean): ReadingCenterColors = when {
    !isDark -> ReadingCenterColors.Light
    isAmoled -> ReadingCenterColors.Amoled
    else -> ReadingCenterColors.Dark
}

/**
 * Re-scopes Material surface/text roles for the Reading center without touching other pages or
 * the user's chosen accent. This keeps every dashboard card, heading and note on one palette;
 * the chart-specific roles remain in [LocalReadingCenterColors].
 */
@Composable
fun ReadingCenterTheme(content: @Composable () -> Unit) {
    val colors = LocalReadingCenterColors.current
    val base = MaterialTheme.colorScheme
    // `base.copy(...)` used to create a fresh ColorScheme on every recomposition of the dashboard
    // wrapper. Keep one instance per (base scheme, palette) pair.
    val colorScheme = remember(base, colors) {
        base.copy(
            background = colors.page,
            surface = colors.page,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary,
            onSurfaceVariant = colors.textSecondary,
            surfaceVariant = colors.raised,
            surfaceContainerLowest = colors.page,
            surfaceContainerLow = colors.card,
            surfaceContainer = colors.card,
            surfaceContainerHigh = colors.card,
            surfaceContainerHighest = colors.raised,
            outlineVariant = colors.divider,
            primaryContainer = colors.raised,
            onPrimaryContainer = colors.textPrimary,
            secondaryContainer = colors.raised,
            onSecondaryContainer = colors.textPrimary,
            tertiaryContainer = colors.raised,
            onTertiaryContainer = colors.textPrimary,
        )
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = {
            CompositionLocalProvider(LocalContentColor provides colors.textPrimary) {
                content()
            }
        },
    )
}
