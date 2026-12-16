package tachiyomi.presentation.core.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** State tint for an active filter. Default/Monet resolve to neutral ink, named presets to their accent ink. */
val ColorScheme.active: Color
    @Composable
    get() = primary
