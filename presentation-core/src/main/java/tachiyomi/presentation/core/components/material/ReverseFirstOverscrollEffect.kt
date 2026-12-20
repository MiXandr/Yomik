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
 * Wraps a platform [OverscrollEffect] so that a drag the list can scroll always reaches the list
 * first, even while an edge stretch is active or still animating.
 *
 * ## Why this exists
 *
 * Android's stretch overscroll (`AndroidEdgeEffectOverscrollEffect`) treats a delta that runs
 * against the stretch as an instruction to unwind it: `applyToScroll` consumes that delta in
 * `pullTop` / `pullBottom` and reports it as consumed, so the scroll callback never sees it. That
 * is the "reach the top/bottom, drag back and the content waits, then jumps" symptom. It is not a
 * dropped gesture and not a main-thread stall.
 *
 * An earlier version of this wrapper tried to remember the stretch direction from the first delta
 * the effect consumed. That is unreliable: a stretch can be created by a fling (`onAbsorb`, with no
 * `applyToScroll` delta at all), and the platform reports `Offset.Zero` for pull-only deltas, so
 * the remembered direction was reset between deltas. The first reverse delta was still eaten by
 * the platform and could then poison the remembered direction.
 *
 * ## What this wrapper changes
 *
 * While the wrapped effect [isInProgress], a vertical delta is offered to the scroll callback
 * first. If the list can scroll in that direction it does so, and the edge effect is not allowed
 * to swallow the same delta. Only what the list cannot use (it is already at the edge, or reaches
 * the edge mid-delta) is forwarded to the platform effect, which can keep or deepen the stretch.
 * No direction is remembered, so this also works for a stretch created by a fling and for
 * consecutive direction changes.
 *
 * Everything else is forwarded to the wrapped effect unchanged: horizontal-only deltas, all fling
 * handling, and all behaviour when no overscroll is in progress. The visual node is delegated to
 * the wrapped effect, so this is a behaviour change only.
 */
class ReverseFirstOverscrollEffect(
    private val wrapped: OverscrollEffect,
) : OverscrollEffect {

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        if (!wrapped.isInProgress || delta.y == 0f) {
            return wrapped.applyToScroll(delta, source, performScroll)
        }

        // Try the list first. Intentionally direction-agnostic: a stretch may come from a fling
        // (where no applyToScroll delta ever happened), and the platform reports Offset.Zero for
        // pull-only deltas, so a remembered sign cannot be trusted.
        val scrolled = performScroll(delta)
        val leftOver = delta - scrolled
        if (leftOver.x == 0f && leftOver.y == 0f) {
            return scrolled
        }

        // The list could not use the rest (it is at the edge): let the platform pull the stretch
        // with it. The scroll has already been performed above, so the effect must not scroll again.
        val overscrolled = wrapped.applyToScroll(leftOver, source) { Offset.Zero }
        return scrolled + overscrolled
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
