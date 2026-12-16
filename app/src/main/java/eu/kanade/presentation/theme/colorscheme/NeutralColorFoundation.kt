package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * One role mapping for both neutral themes. Only the palette changes between day and night;
 * pages, cards, filled controls, selected controls, ink and dividers keep the same relationship:
 *
 * page < controls < selected fill and page < card (raised content).
 * Explicit surface steps avoid relying on tinted elevation overlays or on preset accents.
 */
internal data class NeutralPalette(
    val page: Color,
    val lowest: Color,
    val low: Color,
    val container: Color,
    val card: Color,
    val control: Color,
    val selected: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val outline: Color,
    val divider: Color,
    val surfaceTint: Color,
    val inverseSurface: Color,
    val inverseOnSurface: Color,
    val bright: Color,
    val dim: Color,
)

internal fun ColorScheme.withNeutralFoundation(p: NeutralPalette): ColorScheme = copy(
    background = p.page,
    onBackground = p.primaryText,
    surface = p.page,
    onSurface = p.primaryText,
    surfaceVariant = p.low,
    onSurfaceVariant = p.secondaryText,
    surfaceTint = p.surfaceTint,
    inverseSurface = p.inverseSurface,
    inverseOnSurface = p.inverseOnSurface,
    outline = p.outline,
    outlineVariant = p.divider,
    surfaceDim = p.dim,
    surfaceBright = p.bright,
    surfaceContainerLowest = p.lowest,
    surfaceContainerLow = p.low,
    surfaceContainer = p.container,
    surfaceContainerHigh = p.card,
    surfaceContainerHighest = p.control,
    // Selection and large filled controls belong to the neutral control layer in both modes.
    primaryContainer = p.selected,
    onPrimaryContainer = p.primaryText,
    secondaryContainer = p.selected,
    onSecondaryContainer = p.primaryText,
    tertiaryContainer = p.selected,
    onTertiaryContainer = p.primaryText,
)
