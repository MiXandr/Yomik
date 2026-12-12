package tachiyomi.presentation.core.components.material

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.unit.Velocity

/**
 * Wraps a platform [OverscrollEffect] so that a **reverse** drag at a list edge reaches the list
 * immediately with the finger, instead of first being spent on un-stretching the edge.
 *
 * ## Why this exists (mechanism confirmed from the Compose 1.12 sources, 2026-11-29)
 *
 * Android's stretch overscroll (`AndroidEdgeEffectOverscrollEffect`) puts the list into a *detach*
 * state while an edge is pulled. In that state the list must be told to let go before it follows the
 * finger again, and the signal the platform uses is the **opposite** scroll delta handed to the
 * effect: `applyToScroll` calls `releaseOppositeOverscroll`, which calls
 * `EdgeEffect.onReleaseWithOppositeDelta`. That returned offset is reported as consumed, so it never
 * reaches the scroll position — the drag is swallowed at a `destretchMultiplier`-scaled rate.
 *
 * That is exactly the reported symptom: scroll to the top, see the small "squash and spring back" of
 * the edge, then drag the other way and the content does not follow until the stretch has been paid
 * off. It is not a dropped gesture and not a main-thread stall.
 *
 * ## What this wrapper changes
 *
 * While the wrapped effect [isInProgress] (edge stretched or decaying) and the incoming vertical
 * delta runs **against** the stretch, the delta is given to the scroll first. The stretch then
 * unwinds via its own release animation, so the edge visual still plays — it just no longer blocks
 * the finger.
 *
 * Everything else is forwarded to the wrapped effect unchanged: deltas that deepen the stretch,
 * horizontal deltas, all fling handling, and all behaviour when no overscroll is in progress. The
 * visual node is delegated to the wrapped effect, so this is a behaviour change only.
 */
class ReverseFirstOverscrollEffect(
    private val wrapped: OverscrollEffect,
) : OverscrollEffect {

    /**
     * Direction of the accumulated stretch: +1 / -1 while stretched, 0 when idle. Tracked here
     * because the platform does not expose the displacement publicly.
     */
    private var stretchSign: Int = 0

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        if (!wrapped.isInProgress) {
            stretchSign = 0
            return wrapped.applyToScroll(delta, source, performScroll)
        }

        val incoming = delta.y
        if (incoming == 0f) {
            return wrapped.applyToScroll(delta, source, performScroll)
        }

        if (stretchSign == 0) {
            // First delta of this overscroll cycle: let the effect take it and learn the direction.
            val handled = wrapped.applyToScroll(delta, source, performScroll)
            // The stretch direction is the direction of the delta that went *into* the edge.
            // The platform consumes such a delta outright (nothing is left for the scroll), so the
            // direction has to be read from what it consumed, falling back to the incoming delta
            // when the effect consumed everything and therefore left no remainder to inspect.
            val intoEdge = if (handled.y != 0f) handled.y else incoming
            stretchSign = if (intoEdge > 0f) 1 else -1
            return handled
        }

        // Reverse: give the finger to the list first; only the un-consumed leftovers go to the effect
        // (so it can still decay instead of staying pinned).
        if (incoming * stretchSign < 0) {
            val scrolled = performScroll(delta)
            val leftOver = incoming - scrolled.y
            if (leftOver != 0f) {
                wrapped.applyToScroll(Offset(0f, leftOver), source) { Offset.Zero }
            }
            return scrolled
        }

        val handled = wrapped.applyToScroll(delta, source, performScroll)
        // The effect reported "nothing consumed" while the edge was supposedly active: it settled.
        if (handled.y == 0f && incoming != 0f) stretchSign = 0
        return handled
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        wrapped.applyToFling(velocity, performFling)
    }

    override val isInProgress: Boolean
        get() = wrapped.isInProgress

    override val node: DelegatableNode
        get() = wrapped.node
}

/**
 * Remembers a [ReverseFirstOverscrollEffect] around [base], keeping identity stable across
 * recompositions (the scrollable compares it to decide whether to rebuild its logic).
 */
@Composable
fun rememberReverseFirstOverscrollEffect(base: OverscrollEffect): OverscrollEffect =
    remember(base) { ReverseFirstOverscrollEffect(base) }

/**
 * Convenience for screens that own a `LazyColumn`/`LazyVerticalGrid` directly: resolves the platform
 * overscroll effect and wraps it. Returns null when the platform has no overscroll effect (e.g. a
 * no-op configuration), in which case callers must keep passing null through unchanged.
 */
@Composable
fun rememberReverseFirstOverscrollEffect(): OverscrollEffect? {
    val base = androidx.compose.foundation.rememberOverscrollEffect()
    return remember(base) { base?.let { ReverseFirstOverscrollEffect(it) } }
}
