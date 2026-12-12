package tachiyomi.presentation.core.components.material

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.unit.Velocity
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Locks the behaviour of [ReverseFirstOverscrollEffect].
 *
 * These are the contract tests for the "touch the top, then reverse swipe and the list does not
 * follow" fix: when the platform edge effect is active, a delta that runs **against** the current
 * stretch must reach the scroll callback instead of being consumed by the effect.
 *
 * No Compose runtime is involved: the wrapper is pure logic over the [OverscrollEffect] interface.
 */
class ReverseFirstOverscrollEffectTest {

    /** Configurable stand-in for the platform effect. */
    private class FakeOverscroll(
        var inProgress: Boolean = false,
        /** How much of an incoming delta the real effect would consume while stretched. */
        var consumeRatio: Float = 1f,
    ) : OverscrollEffect {
        var calls = 0
        var lastConsumed: Offset = Offset.Zero

        override fun applyToScroll(
            delta: Offset,
            source: NestedScrollSource,
            performScroll: (Offset) -> Offset,
        ): Offset {
            calls++
            if (!inProgress) return performScroll(delta)
            val consumed = delta * consumeRatio
            lastConsumed = consumed
            return consumed
        }

        override suspend fun applyToFling(
            velocity: Velocity,
            performFling: suspend (Velocity) -> Velocity,
        ) {
            performFling(velocity)
        }

        override val isInProgress: Boolean get() = inProgress

        override val node: DelegatableNode get() = throw UnsupportedOperationException("not used")
    }

    /** Scroll callback that consumes everything it is given (a list that can always scroll). */
    private val scrollAll: (Offset) -> Offset = { it }

    @Test
    fun `when no overscroll is in progress the wrapped effect is used unchanged`() {
        val fake = FakeOverscroll(inProgress = false)
        val sut = ReverseFirstOverscrollEffect(fake)

        val result = sut.applyToScroll(Offset(0f, -37f), NestedScrollSource.UserInput, scrollAll)

        fake.calls shouldBe 1
        result shouldBe Offset(0f, -37f)
    }

    @Test
    fun `a reverse delta while stretched reaches the scroll instead of the edge effect`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        // First delta establishes the stretch direction (+1: the effect consumes it).
        sut.applyToScroll(Offset(0f, 50f), NestedScrollSource.UserInput, scrollAll)

        var scrolledBy = Offset.Zero
        val scrolling: (Offset) -> Offset = { d ->
            scrolledBy = d
            d
        }

        // Opposite direction must go to the scroll, not be eaten by the stretch.
        val result = sut.applyToScroll(Offset(0f, -120f), NestedScrollSource.UserInput, scrolling)

        scrolledBy shouldBe Offset(0f, -120f)
        result shouldBe Offset(0f, -120f)
    }

    @Test
    fun `a same-direction delta is still handled by the edge effect while stretched`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        sut.applyToScroll(Offset(0f, 50f), NestedScrollSource.UserInput, scrollAll)

        var scrolled = false
        val result = sut.applyToScroll(Offset(0f, 30f), NestedScrollSource.UserInput) {
            scrolled = true
            it
        }

        // Deepening the stretch must NOT scroll the list.
        scrolled shouldBe false
        result shouldBe Offset(0f, 30f)
    }

    @Test
    fun `reverse delta is split when the list cannot consume all of it`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        sut.applyToScroll(Offset(0f, 50f), NestedScrollSource.UserInput, scrollAll)

        // The list is already at its end and can only consume 20 of the 120 requested.
        val result = sut.applyToScroll(Offset(0f, -120f), NestedScrollSource.UserInput) {
            Offset(0f, -20f)
        }

        result shouldBe Offset(0f, -20f)
        // The leftover must be offered to the effect so the stretch can decay instead of sticking.
        fake.lastConsumed.y shouldBe -100f
    }

    @Test
    fun `horizontal deltas are forwarded untouched`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        sut.applyToScroll(Offset(0f, 50f), NestedScrollSource.UserInput, scrollAll)
        var scrolled: Offset? = null

        sut.applyToScroll(Offset(-40f, 0f), NestedScrollSource.UserInput) {
            scrolled = it
            it
        }

        // Vertical-only wrapper: horizontal must not be re-routed through the scroll fast path.
        scrolled shouldBe null
    }

    @Test
    fun `isInProgress delegates to the wrapped effect`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)
        sut.isInProgress shouldBe true

        fake.inProgress = false
        sut.isInProgress shouldBe false
    }
}
