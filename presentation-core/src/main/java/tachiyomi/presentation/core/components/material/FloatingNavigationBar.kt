package tachiyomi.presentation.core.components.material

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Floating bottom navigation bar with the existing light, neutral capsule-era design language.
 *
 * The outer container is now a **rounded rectangle** (matching the inner selection slabs), while
 * keeping the same floating inset/shadow/background treatment. The bar can be dragged
 * horizontally: the highlight follows the finger continuously, [onDragPosition] reports that
 * fractional position so the host can move the pager by the same continuous offset (no nearest-
 * page jump), and releasing calls [onSettle] for the final page. A simple tap still selects an
 * item through the regular click handler.
 *
 * `selectedPosition` may be fractional (for example `PagerState.currentPage + offsetFraction`),
 * so a page swipe on the content and a drag on this bar share the same moving highlight.
 */
@Composable
fun FloatingNavigationBar(
    itemCount: Int,
    selectedIndex: Int,
    selectedPosition: Float,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = FloatingNavigationBarDefaults.Height,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    inactiveContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onDragPosition: (Float) -> Unit = {},
    onSettle: (Int) -> Unit = onSelect,
    content: @Composable RowScope.(index: Int, selected: Boolean) -> Unit,
) {
    if (itemCount <= 0) return
    val lastIndex = (itemCount - 1).toFloat()
    val shape = RoundedCornerShape(FloatingNavigationBarDefaults.ContainerCornerRadius)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val paddingPx = with(density) { FloatingNavigationBarDefaults.ContentHorizontalPadding.toPx() }

    val position = remember { mutableFloatStateOf(selectedPosition.coerceIn(0f, lastIndex)) }
    var dragging by remember { mutableStateOf(false) }
    var settling by remember { mutableStateOf(false) }
    var animationJob by remember { mutableStateOf<Job?>(null) }

    // Content-driven swipes (and click animations) drive the highlight with no extra lag.
    // During a bar drag or its short settle animation the finger-owned position wins.
    LaunchedEffect(selectedPosition, dragging, settling) {
        if (!dragging && !settling) {
            position.floatValue = selectedPosition.coerceIn(0f, lastIndex)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(
                start = FloatingNavigationBarDefaults.HorizontalInset,
                end = FloatingNavigationBarDefaults.HorizontalInset,
                bottom = FloatingNavigationBarDefaults.BottomMargin,
            ),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .pointerInput(itemCount, paddingPx) {
                    fun indexAt(x: Float): Int {
                        val usable = (size.width - paddingPx * 2f).coerceAtLeast(1f)
                        val fraction = ((x - paddingPx) / usable * itemCount - 0.5f)
                            .coerceIn(0f, lastIndex)
                        return fraction.roundToInt()
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (itemCount <= 1) return@detectHorizontalDragGestures
                            animationJob?.cancel()
                            dragging = true
                            settling = false
                            val usable = (size.width - paddingPx * 2f).coerceAtLeast(1f)
                            position.floatValue = (
                                ((offset.x - paddingPx) / usable * itemCount - 0.5f)
                                    .coerceIn(0f, lastIndex)
                                )
                            onDragPosition(position.floatValue)
                        },
                        onHorizontalDrag = { change, _ ->
                            if (!dragging) return@detectHorizontalDragGestures
                            change.consume()
                            val usable = (size.width - paddingPx * 2f).coerceAtLeast(1f)
                            position.floatValue = (
                                ((change.position.x - paddingPx) / usable * itemCount - 0.5f)
                                    .coerceIn(0f, lastIndex)
                                )
                            onDragPosition(position.floatValue)
                        },
                        onDragEnd = {
                            if (!dragging) return@detectHorizontalDragGestures
                            dragging = false
                            val target = position.floatValue.roundToInt().coerceIn(0, itemCount - 1)
                            onSettle(target)
                            animationJob = scope.launch {
                                settling = true
                                try {
                                    val start = position.floatValue
                                    Animatable(start).animateTo(
                                        targetValue = target.toFloat(),
                                        animationSpec = spring(
                                            stiffness = Spring.StiffnessMediumLow,
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                        ),
                                    ) {
                                        position.floatValue = value.coerceIn(0f, lastIndex)
                                    }
                                } finally {
                                    settling = false
                                }
                            }
                        },
                        onDragCancel = {
                            if (dragging) {
                                dragging = false
                                // The host has been moving the pager with our fractional position;
                                // snap it back to the nearest page when this gesture is cancelled.
                                onSettle(selectedIndex.coerceIn(0, itemCount - 1))
                                animationJob = scope.launch {
                                    settling = true
                                    try {
                                        Animatable(position.floatValue).animateTo(
                                            targetValue = selectedPosition.coerceIn(0f, lastIndex),
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        ) {
                                            position.floatValue = value.coerceIn(0f, lastIndex)
                                        }
                                    } finally {
                                        settling = false
                                    }
                                }
                            }
                        },
                    )
                }
                // 8dp shadow keeps the bar visibly lifted without a heavy card shadow.
                .shadow(elevation = 8.dp, shape = shape)
                .clip(shape)
                .background(containerColor.copy(alpha = FloatingNavigationBarDefaults.CONTAINER_ALPHA)),
        ) {
            val contentWidth = (maxWidth - FloatingNavigationBarDefaults.ContentHorizontalPadding * 2)
                .coerceAtLeast(1.dp)
            val slotWidth = contentWidth / itemCount
            val highlightWidth = (slotWidth - FloatingNavigationBarDefaults.HighlightSlotGap * 2)
                .coerceAtLeast(1.dp)
            val highlightBasePx = with(density) {
                (FloatingNavigationBarDefaults.ContentHorizontalPadding +
                    FloatingNavigationBarDefaults.HighlightSlotGap).toPx()
            }
            val slotWidthPx = with(density) { slotWidth.toPx() }

            // One moving slab instead of three independently animating backgrounds. It is drawn
            // before the icons and translated in graphicsLayer, so drag frames don't relayout.
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .graphicsLayer {
                        translationX = highlightBasePx + slotWidthPx * position.floatValue
                    }
                    .width(highlightWidth)
                    .height(FloatingNavigationBarDefaults.HighlightHeight)
                    .clip(RoundedCornerShape(FloatingNavigationBarDefaults.HighlightCornerRadius))
                    .background(contentColor.copy(alpha = FloatingNavigationBarDefaults.HIGHLIGHT_ALPHA)),
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = FloatingNavigationBarDefaults.ContentHorizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val rowScope = this
                repeat(itemCount) { index ->
                    val interactionSource = remember(index) { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            // No bounded ripple here. Each item fills a full third of the bar, so
                            // the default ripple paints a large rectangular slab that reads as a
                            // stray three-part frame over the dashboard's continue-reading cards.
                            // Selection feedback is already the moving highlight slab + icon
                            // emphasis; click semantics and drag handling stay untouched.
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(index) },
                            )
                            .semantics {
                                selected = index == selectedIndex
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        // Crossfade two statically tinted icon layers in the draw phase. Reading
                        // position here avoids recomposing/re-tinting icons on every pointer move.
                        Box(
                            modifier = Modifier.graphicsLayer {
                                val emphasis = (1f - abs(position.floatValue - index)).coerceIn(0f, 1f)
                                alpha = 1f - emphasis
                                val scale = 0.92f + 0.08f * emphasis
                                scaleX = scale
                                scaleY = scale
                            },
                        ) {
                            androidx.compose.runtime.CompositionLocalProvider(
                                androidx.compose.material3.LocalContentColor provides inactiveContentColor,
                            ) {
                                content(rowScope, index, false)
                            }
                        }
                        Box(
                            modifier = Modifier.graphicsLayer {
                                val emphasis = (1f - abs(position.floatValue - index)).coerceIn(0f, 1f)
                                alpha = emphasis
                                val scale = 0.92f + 0.08f * emphasis
                                scaleX = scale
                                scaleY = scale
                            },
                        ) {
                            androidx.compose.runtime.CompositionLocalProvider(
                                androidx.compose.material3.LocalContentColor provides contentColor,
                            ) {
                                content(rowScope, index, true)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Shared geometry of the floating bar. The outer and inner corners are rounded rectangles with
 * coordinated radii (not 50% pill corners); insets, height and padding stay centralized so the
 * inner slabs always distribute evenly across the container.
 */
object FloatingNavigationBarDefaults {

    /** Outer container height, excluding the system navigation inset. */
    val Height: Dp = 64.dp

    /** Distance from the screen edges; preserves the existing floating placement. */
    val HorizontalInset: Dp = 20.dp

    /** Gap between the bar and the system navigation area. */
    val BottomMargin: Dp = 16.dp

    /** Padding inside the rounded-rectangle container. */
    val ContentHorizontalPadding: Dp = 8.dp

    /** Moving selection slab inside each equal-width slot. */
    val HighlightHeight: Dp = 48.dp

    /** Breathing room between the slab and its slot edges. */
    val HighlightSlotGap: Dp = 6.dp

    /** Navigation icon size, unchanged from the previous capsule design. */
    val IconSize: Dp = 24.dp

    /** Outer container corner radius: visibly rounded, but no longer a full pill. */
    val ContainerCornerRadius: Dp = 22.dp

    /** Inner slab corner radius, visually coordinated with the outer rectangle. */
    val HighlightCornerRadius: Dp = 16.dp

    /** Neutral selection fill; works in both light and dark themes. */
    const val HIGHLIGHT_ALPHA: Float = 0.10f

    /**
     * Opaque floating surface. The old 0.92 alpha let the dashboard's bright continue-reading
     * covers bleed through the bar as three large rounded rectangles with smaller cover shapes
     * inside them. The bar still floats above content and keeps its rounded shape/shadow, but
     * nothing behind it is visible any more.
     */
    const val CONTAINER_ALPHA: Float = 1f
}
