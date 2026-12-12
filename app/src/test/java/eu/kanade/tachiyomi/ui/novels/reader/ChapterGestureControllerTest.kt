package eu.kanade.tachiyomi.ui.novels.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * Pure-logic tests for the vertical chapter-pull gesture: state machine, resistance curve,
 * threshold, max drag, boundary handling, spring back and chapter transition.
 *
 * The viewport is fixed at 2000 px so every number is exact: threshold = 0.20 * 2000 = 400 px,
 * the pull arms at raw = 1.35 * threshold = 540 px and max drag = 1.25 * threshold = 500 px.
 */
class ChapterGestureControllerTest {

    private val viewport = 2000f
    private val threshold = viewport * ChapterGestureConfig().triggerThresholdFraction
    private val armRaw = threshold * ChapterGestureConfig().armRawFactor
    private val maxDrag = threshold * ChapterGestureConfig().maxDragFactor

    private fun controller() = ChapterGestureController(ChapterGestureConfig())

    private fun pulling(): ChapterGestureController = controller().apply {
        begin(1, viewport, hasTarget = true)
    }

    // ---- state machine: Idle -> Dragging -> Armed ---------------------------

    @Test
    fun `starts idle and does nothing until dragged`() {
        val c = pulling()
        c.state shouldBe ChapterGestureState.IDLE
        c.mode shouldBe ChapterGestureMode.PULL
        c.direction shouldBe 1
        c.rawPull shouldBe 0f
        c.effectiveDrag shouldBe 0f
        c.progress shouldBe 0f
        c.armed shouldBe false
        c.active shouldBe false
    }

    @Test
    fun `idle to dragging accumulates pull and reports progress`() {
        val c = pulling()
        c.drag(100f) shouldBe true
        c.state shouldBe ChapterGestureState.DRAGGING
        c.active shouldBe true
        assertTrue(c.rawPull > 100f - 0.01f && c.rawPull < 100f + 0.01f)
        assertTrue(c.effectiveDrag > 0f)
        assertTrue(c.effectiveDrag < c.rawPull, "resistance must damp the raw drag")
        assertTrue(c.progress in 0f..1f)
    }

    @Test
    fun `dragging to armed happens exactly at the threshold distance`() {
        val c = pulling()
        c.drag(armRaw - 2f)
        c.state shouldBe ChapterGestureState.DRAGGING
        assertTrue(c.progress < 1f)

        c.drag(2f)
        c.state shouldBe ChapterGestureState.ARMED
        assertTrue(c.armed)
        assertTrue(c.progress >= 1f - 1e-3f)
    }

    @Test
    fun `progress just below and just above the arm point is ordered`() {
        val below = pulling().apply { drag(armRaw - 1f) }
        val at = pulling().apply { drag(armRaw) }
        val above = pulling().apply { drag(armRaw + 1f) }
        assertTrue(below.progress < at.progress)
        assertTrue(at.progress <= above.progress)
        assertTrue(at.progress >= 1f - 1e-3f)
    }

    @Test
    fun `stays armed while dragging further`() {
        val c = pulling()
        c.drag(armRaw + 400f)
        c.state shouldBe ChapterGestureState.ARMED
        c.progress shouldBe 1f
    }

    // ---- max drag ----------------------------------------------------------

    @Test
    fun `visual pull is capped at max drag no matter how far the finger goes`() {
        val c = pulling()
        c.drag(100_000f)
        assertTrue(c.effectiveDrag <= maxDrag + 0.01f)
        assertTrue(abs(c.effectiveDrag - maxDrag) < 1f)
        c.state shouldBe ChapterGestureState.ARMED
    }

    @Test
    fun `raw pull is clamped as well`() {
        val c = pulling()
        c.drag(100_000f)
        assertTrue(c.rawPull <= threshold * ChapterGestureConfig().maxRawFactor + 0.01f)
    }

    // ---- resistance curve --------------------------------------------------

    @Test
    fun `resistance is progressive (slope decreases the further you pull)`() {
        val c = pulling()
        val lightEnd = threshold * ChapterGestureConfig().earlyAnchorFactor
        val maxEnd = threshold * ChapterGestureConfig().maxRawFactor
        // Average slope of each resistance segment: light -> heavier -> strongly damped.
        val seg1 = c.resistance(lightEnd) / lightEnd
        val seg2 = (c.resistance(armRaw) - c.resistance(lightEnd)) / (armRaw - lightEnd)
        val seg3 = (c.resistance(maxEnd) - c.resistance(armRaw)) / (maxEnd - armRaw)

        assertTrue(seg1 < 1f, "a short pull must not amplify the finger travel (seg1=$seg1)")
        assertTrue(seg2 < seg1, "damping must grow as the threshold approaches (seg2=$seg2)")
        assertTrue(seg3 < seg2, "past the threshold the pull must be strongly damped (seg3=$seg3)")
        assertTrue(seg3 > 0f, "the pull must still move a little once armed")
    }

    @Test
    fun `resistance hits the configured anchors`() {
        val c = pulling()
        assertTrue(abs(c.resistance(threshold * 0.8f) - threshold * 0.75f) < 0.5f)
        assertTrue(abs(c.resistance(armRaw) - threshold) < 0.5f)
        assertTrue(abs(c.resistance(threshold * 3f) - maxDrag) < 0.5f)
        c.resistance(0f) shouldBe 0f
        c.resistance(-50f) shouldBe 0f
    }

    @Test
    fun `resistance is monotonic`() {
        val c = pulling()
        var previous = -1f
        var raw = 0f
        while (raw <= threshold * 3f) {
            val e = c.resistance(raw)
            assertTrue(e >= previous, "resistance must never decrease (raw=$raw)")
            previous = e
            raw += 10f
        }
    }

    // ---- release: spring back vs transition --------------------------------

    @Test
    fun `dragging to returning when released below the threshold`() {
        val c = pulling()
        c.drag(threshold * 0.5f)
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
        c.startSpringBack(0f)
        c.state shouldBe ChapterGestureState.RETURNING
        c.active shouldBe true
    }

    @Test
    fun `armed to transitioning when released past the threshold`() {
        val c = pulling()
        c.drag(armRaw + 10f)
        c.state shouldBe ChapterGestureState.ARMED
        c.release() shouldBe ChapterGestureRelease.TRANSITION
        c.startTransition(0f)
        c.state shouldBe ChapterGestureState.TRANSITIONING
        c.active shouldBe false
    }

    @Test
    fun `a fast flick below the threshold still springs back - only the full ring arms`() {
        val c = pulling()
        c.drag(threshold * 0.5f)
        c.state shouldBe ChapterGestureState.DRAGGING
        assertTrue(c.progress < 1f)
        // Release velocity never arms the switch by itself: the indicator ring must be full.
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
        c.releaseReason() shouldBe "spring"
    }

    @Test
    fun `a hard flick with a negligible pull cannot skip the threshold`() {
        val c = pulling()
        c.drag(threshold * 0.2f)
        assertTrue(c.progress < 0.5f)
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
        c.releaseReason() shouldBe "spring"
    }

    @Test
    fun `release reason reports the distance trigger`() {
        val c = pulling()
        c.drag(armRaw + 10f)
        c.releaseReason() shouldBe "distance"
        c.release() shouldBe ChapterGestureRelease.TRANSITION
    }

    @Test
    fun `a flick back into the chapter never triggers a switch`() {
        val c = pulling()
        c.drag(threshold * 0.5f)
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
    }

    @Test
    fun `release is inert when no pull is in flight`() {
        val c = pulling()
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
        c.state shouldBe ChapterGestureState.IDLE
    }

    @Test
    fun `repeated release cannot trigger twice`() {
        val c = pulling()
        c.drag(armRaw + 10f)
        c.release() shouldBe ChapterGestureRelease.TRANSITION
        c.startTransition(0f)
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
    }

    // ---- boundary handling -------------------------------------------------

    @Test
    fun `no neighbouring chapter disables the pull when bouncing is off`() {
        val c = ChapterGestureController(ChapterGestureConfig(boundaryBounceEnabled = false))
        c.begin(1, viewport, hasTarget = false)
        c.state shouldBe ChapterGestureState.DISABLED
        c.mode shouldBe ChapterGestureMode.DISABLED
        c.drag(500f) shouldBe false
        c.effectiveDrag shouldBe 0f
        c.progress shouldBe 0f
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
    }

    @Test
    fun `no neighbouring chapter bounces but never arms`() {
        val c = controller()
        c.begin(-1, viewport, hasTarget = false)
        c.mode shouldBe ChapterGestureMode.BOUNCE
        c.direction shouldBe -1
        c.drag(100_000f) shouldBe true
        c.state shouldBe ChapterGestureState.DRAGGING
        c.armed shouldBe false
        assertTrue(c.effectiveDrag <= threshold * ChapterGestureConfig().boundaryBounceMaxFactor + 0.01f)
        assertTrue(c.progress < 1f)
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
    }

    @Test
    fun `cancelled gesture always springs back even when armed`() {
        val c = pulling()
        c.drag(armRaw + 100f)
        c.state shouldBe ChapterGestureState.ARMED
        c.cancelPull()
        c.state shouldBe ChapterGestureState.RETURNING
        c.release() shouldBe ChapterGestureRelease.SPRING_BACK
    }

    @Test
    fun `pull unwinds and hands control back to normal scrolling`() {
        val c = pulling()
        c.drag(300f)
        c.drag(-100f) shouldBe true
        c.state shouldBe ChapterGestureState.DRAGGING
        c.drag(-300f) shouldBe false
        c.state shouldBe ChapterGestureState.IDLE
        c.rawPull shouldBe 0f
        c.effectiveDrag shouldBe 0f
    }

    @Test
    fun `backward direction is symmetric`() {
        val forward = pulling().apply { drag(armRaw + 10f) }
        val backward = controller().apply {
            begin(-1, viewport, hasTarget = true)
            drag(armRaw + 10f)
        }
        backward.direction shouldBe -1
        backward.state shouldBe ChapterGestureState.ARMED
        assertTrue(abs(backward.effectiveDrag - forward.effectiveDrag) < 0.01f)
    }

    // ---- spring back -------------------------------------------------------

    @Test
    fun `spring settles back at rest without jitter`() {
        val c = pulling()
        c.drag(threshold * 0.9f)
        c.startSpringBack(0f)
        val samples = mutableListOf<Float>()
        var frames = 0
        while (c.stepSpring(1f / 60f) && frames < 600) {
            samples += c.rawPull
            frames++
        }
        assertTrue(frames in 1..90, "spring back must settle quickly (frames=$frames)")
        c.state shouldBe ChapterGestureState.IDLE
        c.rawPull shouldBe 0f
        assertTrue(samples.all { it >= 0f })
        // no high frequency oscillation: at most one direction change (the overshoot)
        val deltas = samples.zipWithNext { a, b -> b - a }
        val signChanges = deltas.zipWithNext().count { (a, b) -> (a > 0f) != (b > 0f) }
        assertTrue(signChanges <= 1, "spring must not oscillate (signChanges=$signChanges)")
    }

    @Test
    fun `spring uses the release velocity`() {
        val slow = pulling().apply {
            drag(threshold * 0.5f)
            startSpringBack(0f)
        }
        val fast = pulling().apply {
            drag(threshold * 0.5f)
            startSpringBack(3000f)
        }
        val slowFirst = slow.rawPull
        val fastFirst = fast.rawPull
        slow.stepSpring(1f / 60f)
        fast.stepSpring(1f / 60f)
        // A pull released while still moving outwards first travels further before returning.
        assertTrue(fast.rawPull > fastFirst, "initial velocity must push the pull further out")
        assertTrue(fast.rawPull > slow.rawPull + 10f, "release velocity must change the rebound")
        assertTrue(slow.rawPull < slowFirst)
    }

    @Test
    fun `spring velocity can be read for a momentum hand-off`() {
        val c = pulling()
        c.drag(200f)
        c.startSpringBack(0f)
        c.springVelocity shouldBe 0f
        c.startSpringBack(-1500f)
        assertTrue(c.springVelocity < 0f)
    }

    @Test
    fun `a new touch during the spring restarts a fresh pull measurement`() {
        val c = pulling()
        c.drag(armRaw)
        c.startSpringBack(0f)
        c.state shouldBe ChapterGestureState.RETURNING
        c.interruptSpring() shouldBe true
        c.state shouldBe ChapterGestureState.IDLE
        c.rawPull shouldBe 0f
        c.effectiveDrag shouldBe 0f
        // The new pull is measured from the boundary: sub-threshold pulls can never accumulate
        // across touches into an unintended switch.
        c.drag(50f) shouldBe true
        assertTrue(c.rawPull in 49f..51f)
        c.state shouldBe ChapterGestureState.DRAGGING
        c.interruptSpring() shouldBe false
    }

    // ---- chapter transition ------------------------------------------------

    @Test
    fun `transition is monotonic and lands exactly on the viewport`() {
        val c = pulling()
        c.drag(armRaw + 10f)
        c.startTransition(0f)
        c.transitionOffset shouldBe c.effectiveDrag

        val samples = mutableListOf<Float>()
        var steps = 0
        while (!c.transitionComplete && steps < 5000) {
            samples += c.stepTransition(4f)
            steps++
        }
        assertTrue(samples.zipWithNext().all { (a, b) -> b >= a - 1e-3f }, "transition must be monotonic")
        assertTrue(abs(c.transitionOffset - viewport) < 0.01f)
        c.transitionProgress shouldBe 1f
    }

    @Test
    fun `transition duration stays inside the configured band`() {
        fun framesFor(velocity: Float): Int {
            val c = pulling()
            c.drag(armRaw + 10f)
            c.startTransition(velocity)
            var ms = 0
            while (!c.transitionComplete && ms < 5000) {
                c.stepTransition(1f)
                ms++
            }
            return ms
        }
        val slow = framesFor(0f)
        val fast = framesFor(ChapterGestureConfig().transitionFastVelocity)
        assertTrue(slow in 250..450, "slow release duration out of band: $slow")
        assertTrue(fast in 250..450, "fast release duration out of band: $fast")
        assertTrue(fast <= slow, "a faster release must not take longer")
    }

    @Test
    fun `easing starts fast and lands softly`() {
        ChapterGestureController.easeOutCubic(0f) shouldBe 0f
        ChapterGestureController.easeOutCubic(1f) shouldBe 1f
        assertTrue(ChapterGestureController.easeOutCubic(0.5f) > 0.5f)
        assertTrue(ChapterGestureController.easeOutCubic(0.25f) > ChapterGestureController.easeOutCubic(0.2f))
    }

    @Test
    fun `reset clears every gesture field`() {
        val c = pulling()
        c.drag(armRaw + 10f)
        c.startTransition(0f)
        c.stepTransition(100f)
        c.reset()
        c.state shouldBe ChapterGestureState.IDLE
        c.mode shouldBe ChapterGestureMode.DISABLED
        c.direction shouldBe 0
        c.rawPull shouldBe 0f
        c.effectiveDrag shouldBe 0f
        c.progress shouldBe 0f
        c.transitionOffset shouldBe 0f
        c.transitionComplete shouldBe false
        assertFalse(c.active)
    }

    @Test
    fun `begin restarts a fresh pull`() {
        val c = pulling()
        c.drag(armRaw + 10f)
        c.state shouldBe ChapterGestureState.ARMED
        c.begin(-1, viewport, hasTarget = true)
        c.state shouldBe ChapterGestureState.IDLE
        c.direction shouldBe -1
        c.rawPull shouldBe 0f
    }

    @Test
    fun `a degenerate viewport never divides by zero`() {
        val c = controller()
        c.begin(1, 0f, hasTarget = true)
        // The viewport is clamped to a positive value internally, so nothing becomes NaN/Inf.
        assertTrue(c.threshold.isFinite() && c.threshold > 0f)
        c.drag(100f) shouldBe true
        assertTrue(c.effectiveDrag.isFinite())
        assertTrue(c.progress.isFinite())
        assertTrue(c.progress in 0f..1f)
        c.resistance(50f).isFinite() shouldBe true
    }

    // ---- spring simulation -------------------------------------------------

    @Test
    fun `spring simulation converges for a range of release velocities`() {
        listOf(-4000f, -1000f, 0f, 1000f, 4000f).forEach { v0 ->
            val spring = SpringSimulation(300f, v0, 320f, 0.82f)
            var frames = 0
            while (!spring.atRest && frames < 1000) {
                spring.step(1f / 60f)
                frames++
            }
            assertTrue(frames < 200, "spring did not settle for v0=$v0 (frames=$frames)")
            assertTrue(abs(spring.x) < 1f, "spring did not converge for v0=$v0 (x=${spring.x})")
            assertTrue(spring.x.isFinite() && spring.v.isFinite())
        }
    }

    @Test
    fun `spring simulation tolerates huge and zero frame times`() {
        val spring = SpringSimulation(500f, 0f, 320f, 0.82f)
        spring.step(0f)
        spring.x shouldBe 500f
        spring.step(1f) // 1 second frame: must stay finite and stable
        assertTrue(spring.x.isFinite())
        assertTrue(abs(spring.x) < 1000f)
    }
}
