package eu.kanade.presentation.library.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** A request to scroll the shelf to the file [id] and play the accent highlight. */
data class LibraryLocateUi(val id: Long, val token: Long)

/** Comic shelf variant: the target file plus the pager page that contains it. */
data class LibraryLocatePageUi(val page: Int, val id: Long, val token: Long)

/**
 * Accent-coloured "located" feedback drawn **behind** a shelf item.
 *
 * It never changes layout, size, background or typography: only an accent wash + a thin accent
 * outline are painted behind the existing content, fading in (200 ms), holding briefly and fading
 * out completely (850 ms). The accent is the current theme's primary colour, so it adapts to
 * light, dark, AMOLED and named themes without any hard-coded colour.
 */
@Composable
fun Modifier.locateHighlight(highlighted: Boolean, token: Long?): Modifier {
    if (!highlighted) return this
    val accent = MaterialTheme.colorScheme.primary
    val progress = remember { Animatable(0f) }
    LaunchedEffect(token) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 200))
        delay(650)
        progress.animateTo(0f, tween(durationMillis = 850))
    }
    return this.drawBehind {
        val a = progress.value
        if (a <= 0f) return@drawBehind
        val radius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
        drawRoundRect(
            color = accent.copy(alpha = 0.20f * a),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = accent.copy(alpha = 0.55f * a),
            cornerRadius = radius,
            style = Stroke(width = 1.5.dp.toPx()),
        )
    }
}

/**
 * Draws the locate wash only for the single item being located. All other shelf rows keep their
 * original node tree (no extra Box, Animatable or LaunchedEffect per visible item).
 */
@Composable
fun LocateHighlightBox(
    highlighted: Boolean,
    token: Long?,
    content: @Composable () -> Unit,
) {
    if (!highlighted) {
        content()
    } else {
        Box(Modifier.locateHighlight(true, token)) { content() }
    }
}
