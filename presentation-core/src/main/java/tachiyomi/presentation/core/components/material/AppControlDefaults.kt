package tachiyomi.presentation.core.components.material

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Neutral fills for standard controls in both day and night. Their shape, size, ripple,
 * interaction and state handling stay with Material. Only semantic colour roles are supplied,
 * so day and night share the same mapping without checking the system theme here.
 *
 * Preset accents stay available to plain icons, text and charts; they do not fill large control
 * areas. Primary text and the selected control container are close neutral steps, so a checked
 * control is distinguishable without becoming a bright slab.
 */
object AppControlDefaults {
    private const val DISABLED_ALPHA = 0.38f
    private const val DISABLED_CONTAINER_ALPHA = 0.12f

    /** For the few screens that call Material's own Button directly. */
    @Composable
    fun buttonColors(): ButtonColors {
        val colors = ButtonDefaults.buttonColors()
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            containerColor = scheme.primaryContainer,
            contentColor = scheme.onPrimaryContainer,
            disabledContainerColor = scheme.onSurface.copy(alpha = DISABLED_CONTAINER_ALPHA),
            disabledContentColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
        )
    }

    @Composable
    fun buttonContainerColor(): Color {
        val scheme = MaterialTheme.colorScheme
        return scheme.primaryContainer
    }

    @Composable
    fun buttonContentColor(): Color {
        val scheme = MaterialTheme.colorScheme
        return scheme.onPrimaryContainer
    }

    @Composable
    fun segmentedButtonColors(): SegmentedButtonColors {
        val colors = SegmentedButtonDefaults.colors()
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            activeContainerColor = scheme.primaryContainer,
            activeContentColor = scheme.onPrimaryContainer,
            activeBorderColor = scheme.outline,
            inactiveContainerColor = Color.Transparent,
            inactiveContentColor = scheme.onSurface,
            inactiveBorderColor = scheme.outline,
            disabledActiveContainerColor = scheme.onSurface.copy(alpha = DISABLED_CONTAINER_ALPHA),
            disabledActiveContentColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledActiveBorderColor = scheme.outline.copy(alpha = DISABLED_ALPHA),
            disabledInactiveContainerColor = Color.Transparent,
            disabledInactiveContentColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledInactiveBorderColor = scheme.outline.copy(alpha = DISABLED_ALPHA),
        )
    }

    @Composable
    fun filterChipColors(): SelectableChipColors {
        val colors = FilterChipDefaults.filterChipColors()
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            containerColor = Color.Transparent,
            labelColor = scheme.onSurface,
            leadingIconColor = scheme.onSurface,
            trailingIconColor = scheme.onSurface,
            selectedContainerColor = scheme.primaryContainer,
            selectedLabelColor = scheme.onPrimaryContainer,
            selectedLeadingIconColor = scheme.onPrimaryContainer,
            selectedTrailingIconColor = scheme.onPrimaryContainer,
            disabledContainerColor = Color.Transparent,
            disabledLabelColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledLeadingIconColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledTrailingIconColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledSelectedContainerColor = scheme.onSurface.copy(alpha = DISABLED_CONTAINER_ALPHA),
            disabledSelectedLabelColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledSelectedLeadingIconColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledSelectedTrailingIconColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
        )
    }

    @Composable
    fun switchColors(): SwitchColors {
        val colors = SwitchDefaults.colors()
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            checkedThumbColor = scheme.onPrimaryContainer,
            checkedTrackColor = scheme.primaryContainer,
            checkedBorderColor = scheme.primaryContainer,
            checkedIconColor = scheme.surface,
            uncheckedThumbColor = scheme.outline,
            uncheckedTrackColor = scheme.surfaceContainerHighest,
            uncheckedBorderColor = scheme.outline,
            disabledCheckedThumbColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledCheckedTrackColor = scheme.onSurface.copy(alpha = DISABLED_CONTAINER_ALPHA),
            disabledCheckedBorderColor = Color.Transparent,
            disabledUncheckedThumbColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledUncheckedTrackColor = scheme.onSurface.copy(alpha = DISABLED_CONTAINER_ALPHA),
            disabledUncheckedBorderColor = scheme.onSurface.copy(alpha = DISABLED_CONTAINER_ALPHA),
        )
    }

    @Composable
    fun checkboxColors(): CheckboxColors {
        val colors = CheckboxDefaults.colors()
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            checkedCheckmarkColor = scheme.onPrimaryContainer,
            checkedBoxColor = scheme.primaryContainer,
            checkedBorderColor = scheme.primaryContainer,
            uncheckedColor = scheme.outline,
            disabledCheckedColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledUncheckedColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
        )
    }

    @Composable
    fun radioButtonColors(): RadioButtonColors {
        val colors = RadioButtonDefaults.colors()
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            selectedColor = scheme.onSurface,
            unselectedColor = scheme.outline,
            disabledSelectedColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
            disabledUnselectedColor = scheme.onSurface.copy(alpha = DISABLED_ALPHA),
        )
    }

    @Composable
    fun sliderColors(): SliderColors {
        val colors = SliderDefaults.colors()
        val scheme = MaterialTheme.colorScheme
        val disabledThumb = scheme.onSurface.copy(alpha = DISABLED_ALPHA)
        val disabledTrack = scheme.onSurface.copy(alpha = DISABLED_CONTAINER_ALPHA)
        return colors.copy(
            thumbColor = scheme.onSurface,
            activeTrackColor = scheme.outline,
            activeTickColor = scheme.onSurfaceVariant,
            inactiveTrackColor = scheme.primaryContainer,
            inactiveTickColor = scheme.outline,
            disabledThumbColor = disabledThumb,
            disabledActiveTrackColor = disabledTrack,
            disabledActiveTickColor = disabledTrack,
            disabledInactiveTrackColor = disabledTrack,
            disabledInactiveTickColor = disabledTrack,
        )
    }
}
