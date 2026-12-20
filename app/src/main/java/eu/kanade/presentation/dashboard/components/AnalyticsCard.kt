package eu.kanade.presentation.dashboard.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.LocalReadingCenterColors
import tachiyomi.presentation.core.components.material.padding

/**
 * Shared Reading center analytics card: a barely-there vertical gradient plus a thin
 * light-facing rim. The fixed dark fill stays dark; the gradient only adds material depth.
 * Keeps the existing margins, large corner shape and padded content footprint.
 */
@Composable
internal fun AnalyticsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalReadingCenterColors.current
    val shape = MaterialTheme.shapes.extraLarge
    // These brushes were rebuilt on every composition of the card. Cache them per palette so a
    // state update (scan progress, reading session write, ...) does not allocate new gradient
    // shaders for every analytics card.
    val backgroundBrush = remember(colors) {
        Brush.verticalGradient(listOf(colors.cardTop, colors.cardBottom))
    }
    val borderBrush = remember(colors) {
        Brush.verticalGradient(listOf(colors.cardEdgeTop, colors.cardEdgeBottom))
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = Color.Transparent,
            contentColor = colors.textPrimary,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    brush = backgroundBrush,
                    shape = shape,
                )
                .border(
                    width = 0.75.dp,
                    brush = borderBrush,
                    shape = shape,
                ),
            content = content,
        )
    }
}
