package tachiyomi.presentation.core.components.material

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp

/**
 * Pull-to-refresh with the same indicator and visual language as Material 3's `PullToRefresh`,
 * but without its two costs on the scroll hot path:
 *
 *  1. The stock node launches a coroutine and snaps an `Animatable` for **every** user-input scroll
 *     delta — even when the list is nowhere near the top and the pull distance is zero. This
 *     variant accumulates the drag in a plain float and writes one `MutableFloatState`. No
 *     coroutine, mutex or animation object is touched while an ordinary drag is in progress.
 *  2. When a stretched list is dragged back, the stock node consumes the first part of that
 *     reverse drag (`distancePulled + delta`) to retract its indicator, so the list does not follow
 *     the finger until the whole pulled distance has been "paid back". This variant retracts the
 *     indicator **and** lets the list scroll at the same time: [onPreScroll] never consumes a
 *     reverse delta. The platform stretch effect is handled separately by
 *     [ReverseFirstOverscrollEffect], which forwards reverse drags to the scroll as well.
 *
 * Everything else mirrors the Material 3 behaviour: only leftover downward deltas (`available.y > 0`)
 * at the top are consumed, the pull is scaled by 0.5 and the same resistance curve is used after
 * the positional threshold, releasing past the threshold calls [onRefresh], and the indicator
 * animates to its resting position while refreshing.
 */
@Composable
fun ResponsivePullRefresh(
    refreshing: Boolean,
    enabled: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    indicatorPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val state = remember { ResponsivePullToRefreshState() }
    val currentOnRefresh = rememberUpdatedState(onRefresh)
    val currentEnabled = rememberUpdatedState(enabled)
    val currentRefreshing = rememberUpdatedState(refreshing)
    val thresholdPx = with(LocalDensity.current) { PullToRefreshDefaults.PositionalThreshold.toPx() }
    val connection = remember(state, thresholdPx) {
        ResponsivePullToRefreshConnection(
            state = state,
            enabledState = currentEnabled,
            refreshingState = currentRefreshing,
            onRefresh = { currentOnRefresh.value() },
            thresholdPx = thresholdPx,
        )
    }

    LaunchedEffect(refreshing) {
        if (refreshing) {
            state.animateToThreshold()
        } else if (state.distanceFraction > 0f) {
            state.animateToHidden()
        }
    }

    val indicatorVisible by remember {
        derivedStateOf { state.distanceFraction > 0f }
    }

    Box(modifier = modifier.nestedScroll(connection)) {
        content()

        // At rest the Material indicator is fully transparent. Do not even compose it while the
        // pull fraction is zero: that keeps its layout/draw nodes off the dashboard's scroll frames.
        if (refreshing || indicatorVisible) {
            PullToRefreshDefaults.Indicator(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(indicatorPadding),
                isRefreshing = refreshing,
                state = state,
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * State of [ResponsivePullRefresh].
 *
 * [distanceFraction] is backed by a `MutableFloatState`: the indicator reads it in its
 * `graphicsLayer` block, so drag updates invalidate the draw layer only (no recomposition).
 */
@Stable
class ResponsivePullToRefreshState : PullToRefreshState {
    private val fraction = mutableFloatStateOf(0f)
    private val mutex = MutatorMutex()

    private var animating = false

    override val distanceFraction: Float
        get() = fraction.floatValue

    override val isAnimating: Boolean
        get() = animating

    override suspend fun snapTo(targetValue: Float) {
        mutex.mutate { fraction.floatValue = targetValue.coerceAtLeast(0f) }
    }

    override suspend fun animateToThreshold() = animateTo(1f)

    override suspend fun animateToHidden() = animateTo(0f)

    /** Main-thread, non-suspending drag update used by the nested-scroll connection. */
    fun dragTo(value: Float) {
        fraction.floatValue = value.coerceIn(0f, MAX_FRACTION)
    }

    private suspend fun animateTo(target: Float) {
        mutex.mutate {
            animating = true
            try {
                val animation = Animatable(fraction.floatValue)
                animation.animateTo(target) {
                    fraction.floatValue = this.value.coerceIn(0f, MAX_FRACTION)
                }
            } finally {
                animating = false
            }
        }
    }

    private companion object {
        const val MAX_FRACTION = 2f
    }
}

/**
 * Nested-scroll connection of [ResponsivePullRefresh].
 *
 * Kept as a plain (non-composable) class so its consumption contract can be unit tested without a
 * Compose UI host.
 */
class ResponsivePullToRefreshConnection(
    private val state: ResponsivePullToRefreshState,
    private val enabledState: State<Boolean>,
    private val refreshingState: State<Boolean>,
    private val onRefresh: () -> Unit,
    private val thresholdPx: Float,
) : NestedScrollConnection {

    private fun fractionFor(rawDistance: Float): Float =
        pullRefreshFraction(rawDistance, thresholdPx)

    private var distancePulled = 0f

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (!enabledState.value || refreshingState.value || state.isAnimating) return Offset.Zero
        if (distancePulled <= 0f || available.y >= 0f) return Offset.Zero

        // Reverse drag: retract the indicator while the list scrolls by the same delta. Nothing is
        // consumed here — this is the fix for the "list stays locked after reaching the top" bug.
        distancePulled = (distancePulled + available.y).coerceAtLeast(0f)
        state.dragTo(fractionFor(distancePulled))
        return Offset.Zero
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (!enabledState.value || refreshingState.value || state.isAnimating) return Offset.Zero
        if (available.y <= 0f) return Offset.Zero

        distancePulled += available.y
        state.dragTo(fractionFor(distancePulled))
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (distancePulled <= 0f) return Velocity.Zero

        val pull = distancePulled
        distancePulled = 0f
        val shouldRefresh = enabledState.value && !refreshingState.value &&
            pull * DRAG_MULTIPLIER >= thresholdPx
        if (shouldRefresh) {
            onRefresh()
            state.animateToThreshold()
        } else if (refreshingState.value) {
            state.animateToThreshold()
        } else {
            state.animateToHidden()
        }

        // Consume the downward velocity that belonged to the pull; an upward fling is handed back
        // to the list so a fast reverse gesture still flings naturally.
        return if (available.y > 0f) Velocity(0f, available.y) else Velocity.Zero
    }
}

/** Visual pull distance as a fraction of the threshold (same curve as Material 3). */
fun pullRefreshFraction(rawDistance: Float, thresholdPx: Float): Float {
    if (thresholdPx <= 0f) return 0f
    val adjusted = rawDistance * DRAG_MULTIPLIER
    if (adjusted <= thresholdPx) return adjusted / thresholdPx
    val progress = (adjusted / thresholdPx - 1f).coerceIn(0f, 2f)
    return 1f + progress - progress * progress / 4f
}

private const val DRAG_MULTIPLIER = 0.5f
