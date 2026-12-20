package tachiyomi.presentation.core.components.material

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.unit.Velocity
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * Locks the behaviour of [ReverseFirstOverscrollEffect].
 *
 * Contract: while a platform edge effect is active (stretched, decaying or still absorbing a
 * fling), a delta the list can scroll must reach the scroll callback first. Only the part the list
 * cannot consume is offered to the edge effect. This must not depend on remembering a "stretch
 * direction": a fling-created stretch has no preceding scroll delta, and the platform returns
 * Offset.Zero for pull-only deltas.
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
    fun `a delta the list can scroll reaches the scroll callback and not the active edge effect`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        var scrolledBy = Offset.Zero
        val scrolling: (Offset) -> Offset = { d ->
            scrolledBy = d
            d
        }

        val result = sut.applyToScroll(Offset(0f, -120f), NestedScrollSource.UserInput, scrolling)

        scrolledBy shouldBe Offset(0f, -120f)
        result shouldBe Offset(0f, -120f)
        // The edge effect never saw the delta, so it cannot spend it on un-stretching.
        fake.calls shouldBe 0
    }

    @Test
    fun `a fling-created stretch does not delay the first reverse drag`() {
        // No previous applyToScroll call: exactly the state after a fling hit the edge and the
        // platform absorbed the leftover velocity. The old sign-tracking wrapper had no direction
        // to work with here and let the effect eat the first reverse delta.
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        var scrolledBy = Offset.Zero
        val result = sut.applyToScroll(Offset(0f, -90f), NestedScrollSource.UserInput) {
            scrolledBy = it
            it
        }

        scrolledBy shouldBe Offset(0f, -90f)
        result shouldBe Offset(0f, -90f)
        fake.calls shouldBe 0
    }

    @Test
    fun `a delta the list cannot consume is offered to the edge effect`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        var scrollTried = false
        val result = sut.applyToScroll(Offset(0f, 30f), NestedScrollSource.UserInput) {
            scrollTried = true
            Offset.Zero
        }

        // Deepening the stretch must not move the list, but the effect still gets the delta.
        scrollTried shouldBe true
        fake.lastConsumed shouldBe Offset(0f, 30f)
        result shouldBe Offset(0f, 30f)
    }

    @Test
    fun `repeated pull-only deltas do not poison a later reverse drag`() {
        // The platform returns Offset.Zero for pull-only deltas (nothing was scrolled). The old
        // wrapper used that zero to reset its remembered direction, so the next reverse delta was
        // eaten and the one after that was misread as "same direction".
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        val bottomEdgeScroll: (Offset) -> Offset = { d ->
            if (d.y < 0f) d else Offset.Zero
        }

        repeat(3) {
            sut.applyToScroll(Offset(0f, 40f), NestedScrollSource.UserInput, bottomEdgeScroll)
        }
        fake.calls shouldBe 3

        var scrolledBy = Offset.Zero
        val result = sut.applyToScroll(Offset(0f, -150f), NestedScrollSource.UserInput) {
            scrolledBy = it
            it
        }

        scrolledBy shouldBe Offset(0f, -150f)
        result shouldBe Offset(0f, -150f)
        fake.calls shouldBe 3
    }

    @Test
    fun `reverse delta is split when the list cannot consume all of it`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        // The list is already at its end and can only consume 20 of the 120 requested.
        val result = sut.applyToScroll(Offset(0f, -120f), NestedScrollSource.UserInput) {
            Offset(0f, -20f)
        }

        // The scroll plus what the effect consumed make up the reported total.
        result shouldBe Offset(0f, -120f)
        // The leftover must be offered to the effect so the stretch can decay instead of sticking.
        fake.lastConsumed.y shouldBe -100f
    }

    @Test
    fun `horizontal deltas are forwarded untouched`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)
        var scrolled: Offset? = null

        sut.applyToScroll(Offset(-40f, 0f), NestedScrollSource.UserInput) {
            scrolled = it
            it
        }

        // Vertical-only wrapper: horizontal must not be re-routed through the scroll fast path.
        scrolled shouldBe null
    }

    @Test
    fun `fling handling is forwarded unchanged`() {
        val fake = FakeOverscroll(inProgress = true)
        val sut = ReverseFirstOverscrollEffect(fake)

        var received: Velocity? = null
        runBlocking {
            sut.applyToFling(Velocity(0f, -500f)) { velocity ->
                received = velocity
                velocity
            }
        }

        received shouldBe Velocity(0f, -500f)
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
