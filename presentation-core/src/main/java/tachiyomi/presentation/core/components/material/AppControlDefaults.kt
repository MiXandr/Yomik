package tachiyomi.presentation.core.components.material

import androidx.compose.foundation.isSystemInDarkTheme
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
 * Neutral fills for standard controls in dark mode. Their shape, size, ripple, interaction and
 * state handling stay with Material. Light mode returns the original Material palettes unchanged.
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
        if (!isSystemInDarkTheme()) return colors
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            containerColor = scheme.primaryContainer,
            contentColor = scheme.onPrimaryContainer,
        )
    }

    @Composable
    fun buttonContainerColor(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.primaryContainer else scheme.primary
    }

    @Composable
    fun buttonContentColor(): Color {
        val scheme = MaterialTheme.colorScheme
        return if (isSystemInDarkTheme()) scheme.onPrimaryContainer else scheme.onPrimary
    }

    @Composable
    fun segmentedButtonColors(): SegmentedButtonColors {
        val colors = SegmentedButtonDefaults.colors()
        if (!isSystemInDarkTheme()) return colors
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            activeContainerColor = scheme.primaryContainer,
            activeContentColor = scheme.onPrimaryContainer,
            activeBorderColor = scheme.primaryContainer,
        )
    }

    @Composable
    fun filterChipColors(): SelectableChipColors {
        val colors = FilterChipDefaults.filterChipColors()
        if (!isSystemInDarkTheme()) return colors
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            selectedContainerColor = scheme.primaryContainer,
            selectedLabelColor = scheme.onPrimaryContainer,
            selectedLeadingIconColor = scheme.onPrimaryContainer,
            selectedTrailingIconColor = scheme.onPrimaryContainer,
        )
    }

    @Composable
    fun switchColors(): SwitchColors {
        val colors = SwitchDefaults.colors()
        if (!isSystemInDarkTheme()) return colors
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            checkedThumbColor = scheme.onPrimaryContainer,
            checkedTrackColor = scheme.primaryContainer,
            checkedBorderColor = scheme.primaryContainer,
            checkedIconColor = scheme.surface,
        )
    }

    @Composable
    fun checkboxColors(): CheckboxColors {
        val colors = CheckboxDefaults.colors()
        if (!isSystemInDarkTheme()) return colors
        val scheme = MaterialTheme.colorScheme
        return colors.copy(
            checkedCheckmarkColor = scheme.onPrimaryContainer,
            checkedBoxColor = scheme.primaryContainer,
            checkedBorderColor = scheme.primaryContainer,
        )
    }

    @Composable
    fun radioButtonColors(): RadioButtonColors {
        val colors = RadioButtonDefaults.colors()
        if (!isSystemInDarkTheme()) return colors
        return colors.copy(selectedColor = MaterialTheme.colorScheme.onSurface)
    }

    @Composable
    fun sliderColors(): SliderColors {
        val colors = SliderDefaults.colors()
        if (!isSystemInDarkTheme()) return colors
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
