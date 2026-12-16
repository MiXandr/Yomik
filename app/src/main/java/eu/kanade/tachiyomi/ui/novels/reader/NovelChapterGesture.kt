package eu.kanade.tachiyomi.ui.novels.reader

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Central tuning block for the vertical chapter-pull gesture.
 *
 * Everything that shapes the feel lives here so later hand-tuning never has to touch the gesture
 * architecture: distances are relative to the viewport (never fixed dp), and all curve/spring
 * parameters are named.
 *
 * @param triggerThresholdFraction trigger distance as a fraction of the viewport height
 *   (spec: ~18%-25%). Reaching it means progress = 1.0 and the gesture arms.
 * @param maxDragFactor hard cap on the visual pull, as a multiple of the trigger threshold
 *   (spec: 1.15-1.30). The page can never be dragged further than this.
 * @param earlyAnchorFactor raw drag (x threshold) at which the pull has reached
 *   [earlyAnchorProgress]; with the defaults the resistance curve starts at ~0.94 px per px and
 *   gets progressively heavier.
 * @param earlyAnchorProgress progress at [earlyAnchorFactor].
 * @param armRawFactor raw drag (x threshold) at which progress reaches 1.0 and the gesture arms.
 *   With the defaults arming costs ~27% of the viewport in finger travel.
 * @param maxRawFactor raw drag (x threshold) at which the pull is fully capped at [maxDragFactor];
 *   past the threshold the curve is strongly damped so the page barely moves any further.
 * @param springStiffness spring constant of the spring-back (omega = sqrt(stiffness) rad/s).
 * @param springDampingRatio damping ratio of the spring-back (1.0 = critically damped).
 * @param transitionMinDurationMs chapter transition duration when released with a fast flick.
 * @param transitionMaxDurationMs chapter transition duration when released slowly.
 * @param transitionFastVelocity pull velocity (px/s) at which the transition takes its minimum
 *   duration; slower releases interpolate up to [transitionMaxDurationMs].
 * @param boundaryBounceEnabled when there is no neighbouring chapter (first/last chapter), allow a
 *   heavily damped rubber-band bounce that always springs back instead of hard-clamping.
 * @param boundaryBounceMaxFactor bounce travel cap, as a multiple of the trigger threshold.
 * @param chapterStartSpacerDp empty zone above the first line of text-only chapters (chapters that
 *   begin with an image keep the image flush to the top), so the backward chapter-pull indicator
 *   lives in empty space instead of on top of the first line.
 * @param chapterEndSpacerDp empty zone appended below the last line of every chapter, so the
 *   chapter-pull indicator and the swipe gesture live in empty space instead of on top of the
 *   final line of text.
 */
data class ChapterGestureConfig(
    val triggerThresholdFraction: Float = 0.20f,
    val maxDragFactor: Float = 1.25f,
    val earlyAnchorFactor: Float = 0.80f,
    val earlyAnchorProgress: Float = 0.75f,
    val armRawFactor: Float = 1.35f,
    val maxRawFactor: Float = 3f,
    val springStiffness: Float = 320f,
    val springDampingRatio: Float = 0.82f,
    val transitionMinDurationMs: Int = 250,
    val transitionMaxDurationMs: Int = 420,
    val transitionFastVelocity: Float = 1800f,
    val boundaryBounceEnabled: Boolean = true,
    val boundaryBounceMaxFactor: Float = 0.35f,
    val chapterStartSpacerDp: Int = 48,
    val chapterEndSpacerDp: Int = 48,
    val indicatorDiameterDp: Int = 36,
    val indicatorOffsetDp: Int = 0,
    val indicatorStrokeDp: Int = 3,
    val indicatorLineDp: Int = 2,
    val indicatorLabelMinProgress: Float = 0.15f,
    val indicatorLabelMaxWidthFraction: Float = 0.74f,
    /**
     * Size of the indicator's target-chapter label ("上一章 · 卡塞尔之门"), em of the body font. The
     * label is one ellipsized line, so this is also the height of its text box.
     */
    val indicatorLabelSizeEm: Float = 0.78f,
    /**
     * Baseline of the indicator's target-chapter label, as a multiple of the **label's own** text
     * size, measured down from the badge's outer edge. See
     * [ChapterPullIndicatorGeometry.labelBaselineFromCenterPx].
     */
    val indicatorLabelBaselineGapEm: Float = 1.35f,
    /** Vertical padding of the label's pill background, dp. */
    val indicatorLabelPadVdp: Float = 5f,
    /**
     * Empty band kept between the indicator's lowest painted pixel and the chapter title block's
     * first row, em of the body font. This is what turns "the label happens not to hit the kicker
     * row at one font size" into a real, font-size-independent separation.
     */
    val indicatorTitleClearanceEm: Float = 1.00f,
)

/**
 * Vertical geometry of the chapter-pull indicator, shared by the code that **draws** the indicator
 * and the code that **lays out** the chapter title block.
 *
 * It exists because of a real rendering bug (user screenshot: 「上一章 · 卡塞尔之门」 sitting on top
 * of 「第二幕」). The indicator is anchored to the *seam* — `seamY = topPad + e` for a backward pull
 * — and the outgoing chapter is displaced down by that same `e`, so the seam is exactly the
 * chapter's own top edge, i.e. the top of its title block. The indicator paints **downwards** from
 * there: the badge plus the label pill under it. The title block reserved a fixed `1.60 em` top gap,
 * but the pill actually reaches
 * `radius + stroke + 1.35 × labelSize + padV` below the seam — about `2.5 em` at the default
 * 18 sp / 420 dpi — so the pill covered the first title row by roughly `0.9 em`, exactly as the
 * screenshot showed.
 *
 * The two quantities also scale differently: the badge is dp-based, the label is em-based. No single
 * fixed offset could ever be right for all 字号, densities and label lengths — which is why the fix
 * is not "move the text down a few pixels" but a reserved band derived from this class.
 *
 * Both sides now read the extent from this ONE place: [titleTopInsetPx] is the band the title block
 * keeps free above its first row, and the drawing code uses the very same fields, so the two can
 * never drift apart again.
 */
class ChapterPullIndicatorGeometry(
    private val config: ChapterGestureConfig,
    val density: Float,
) {
    /** Badge radius of the ring itself. */
    val radius: Float = config.indicatorDiameterDp / 2f * density

    val stroke: Float = config.indicatorStrokeDp * density

    /** Half thickness of the horizontal progress line. */
    val lineHalf: Float = config.indicatorLineDp * density / 2f

    /** Vertical offset of the indicator from the seam. */
    val offset: Float = config.indicatorOffsetDp * density

    /** Text size of the target-chapter label ("上一章 · …"); one ellipsized line. */
    fun labelSizePx(fontPx: Float): Float = fontPx * config.indicatorLabelSizeEm

    /**
     * Label baseline, measured from the badge centre (positive = below):
     * `radius + stroke + labelSize × gap`.
     */
    fun labelBaselineFromCenterPx(fontPx: Float): Float =
        radius + stroke + labelSizePx(fontPx) * config.indicatorLabelBaselineGapEm

    /** Vertical padding of the label's pill background. */
    fun labelPadVPx(): Float = config.indicatorLabelPadVdp * density

    /** Bottom edge of the label pill — the lowest painted pixel when the label is shown. */
    fun labelBottomFromCenterPx(fontPx: Float): Float =
        labelBaselineFromCenterPx(fontPx) + labelPadVPx()

    /** Bottom edge of the badge disc, including the outer halo drawn while armed. */
    fun badgeBottomFromCenterPx(): Float = radius + stroke * ARMED_HALO_STROKE_FACTOR

    /**
     * How far the indicator reaches BELOW the seam: the union of the badge halo and the label pill.
     * This is the amount the incoming chapter's title block must keep clear.
     */
    fun bottomExtentFromCenterPx(fontPx: Float): Float =
        max(labelBottomFromCenterPx(fontPx), badgeBottomFromCenterPx())

    /**
     * Document-Y band the chapter title block reserves above its first row, so the indicator can
     * never touch the title: the indicator's own extent plus a readable clearance (proportional to
     * the body font, with a density-based floor so a hairline of air always remains).
     *
     * The caller takes `max(design gap, this)` — at small font sizes the design gap wins, at large
     * ones this does, and the title block simply grows to fit. Nothing is clipped or shrunk.
     */
    fun titleTopInsetPx(fontPx: Float): Int {
        val clearance = max(fontPx * config.indicatorTitleClearanceEm, MIN_CLEARANCE_DP * density)
        return ceil(bottomExtentFromCenterPx(fontPx) + clearance).toInt().coerceAtLeast(0)
    }

    companion object {
        /** Stroke multiplier of the armed outer halo (see `NovelPagedView.drawGestureIndicator`). */
        const val ARMED_HALO_STROKE_FACTOR = 1.6f

        /** Floor of the clearance between the indicator and the title, dp. */
        private const val MIN_CLEARANCE_DP = 6f
    }
}

/** Explicit gesture states (never inferred from scattered offset comparisons). */
enum class ChapterGestureState {
    IDLE,
    DRAGGING,
    ARMED,
    RETURNING,
    TRANSITIONING,
    DISABLED,
}

/** Whether a chapter can be pulled in at all, and how hard the boundary resists. */
enum class ChapterGestureMode {
    /** A neighbouring chapter document is available: full pull + threshold + transition. */
    PULL,

    /** No neighbouring chapter (book edge): damped bounce only, never arms. */
    BOUNCE,

    /** No neighbouring chapter and bouncing disabled: the gesture cannot start. */
    DISABLED,
}

/** What releasing the finger must do. */
enum class ChapterGestureRelease {
    SPRING_BACK,
    TRANSITION,
}

/**
 * Pure-logic controller for the vertical chapter-pull gesture. No Android dependencies, so the
 * whole state machine, resistance curve, threshold and spring can be unit tested on the JVM.
 *
 * Coordinate conventions:
 * - `rawPull` is the accumulated finger travel (px) *past* the chapter boundary, always >= 0.
 * - `effectiveDrag` is the damped on-screen displacement produced by [rawPull].
 * - `direction` is +1 when the next chapter is pulled in, -1 for the previous chapter.
 * - Release velocity is expressed in the pull direction (positive = still pulling further).
 */
class ChapterGestureController(
    val config: ChapterGestureConfig = ChapterGestureConfig(),
) {

    var state: ChapterGestureState = ChapterGestureState.IDLE
        private set

    var mode: ChapterGestureMode = ChapterGestureMode.DISABLED
        private set

    var direction: Int = 0
        private set

    var rawPull: Float = 0f
        private set

    var viewportHeight: Float = 0f
        private set

    /** Visual displacement of the current chapter for the current pull. */
    val effectiveDrag: Float
        get() = resistance(rawPull)

    val threshold: Float
        get() = viewportHeight * config.triggerThresholdFraction

    /** Hard cap on [effectiveDrag] (smaller at book edges so a bounce can never run away). */
    val maxDrag: Float
        get() = threshold * if (mode == ChapterGestureMode.BOUNCE) {
            config.boundaryBounceMaxFactor
        } else {
            config.maxDragFactor
        }

    /** Completion of the pull relative to the trigger threshold, clamped to 0..1. */
    val progress: Float
        get() = if (threshold <= 0f) 0f else (effectiveDrag / threshold).coerceIn(0f, 1f)

    val armed: Boolean
        get() = state == ChapterGestureState.ARMED

    /** True while the pull owns the touch stream (normal scrolling is suspended). */
    val active: Boolean
        get() = state == ChapterGestureState.DRAGGING ||
            state == ChapterGestureState.ARMED ||
            state == ChapterGestureState.RETURNING

    // --- chapter transition -------------------------------------------------

    var transitionOffset: Float = 0f
        private set

    private var transitionFrom = 0f
    private var transitionTo = 0f
    private var transitionElapsedMs = 0f
    private var transitionDurationMs = 1f

    /** 0..1 completion of the chapter transition (used to fade the indicator out). */
    val transitionProgress: Float
        get() = if (transitionDurationMs <= 0f) 1f else (transitionElapsedMs / transitionDurationMs).coerceIn(0f, 1f)

    val transitionComplete: Boolean
        get() = state == ChapterGestureState.TRANSITIONING && transitionElapsedMs >= transitionDurationMs

    // --- spring back --------------------------------------------------------

    private var spring: SpringSimulation? = null

    /**
     * Starts (or restarts) the pull. [hasTarget] is true when the neighbouring chapter's document
     * is already built, i.e. the incoming chapter can actually be rendered while pulling.
     */
    fun begin(direction: Int, viewportHeightPx: Float, hasTarget: Boolean, initialRaw: Float = 0f) {
        this.direction = if (direction >= 0) 1 else -1
        this.viewportHeight = max(viewportHeightPx, 1f)
        mode = when {
            hasTarget -> ChapterGestureMode.PULL
            config.boundaryBounceEnabled -> ChapterGestureMode.BOUNCE
            else -> ChapterGestureMode.DISABLED
        }
        spring = null
        transitionElapsedMs = 0f
        transitionOffset = 0f
        rawPull = if (mode == ChapterGestureMode.DISABLED) {
            0f
        } else {
            initialRaw.coerceIn(0f, threshold * config.maxRawFactor)
        }
        state = when {
            mode == ChapterGestureMode.DISABLED -> ChapterGestureState.DISABLED
            rawPull > 0f -> pullState()
            else -> ChapterGestureState.IDLE
        }
    }

    /**
     * Accumulates [delta] px of finger travel in the pull direction (negative unwinds the pull).
     * Returns true while the pull still owns the gesture; false when it has fully unwound and
     * normal scrolling should take over again.
     */
    fun drag(delta: Float): Boolean {
        if (mode == ChapterGestureMode.DISABLED) return false
        if (state == ChapterGestureState.TRANSITIONING) return false
        spring = null
        val next = (rawPull + delta).coerceIn(0f, threshold * config.maxRawFactor)
        if (next <= 0f && delta < 0f) {
            reset()
            return false
        }
        rawPull = next
        state = pullState()
        return true
    }

    /**
     * Decides what releasing the finger does. The chapter switches **only** when the pull has
     * reached the trigger threshold (the indicator ring is full, progress >= 1.0); anything less
     * springs back, regardless of release velocity. Velocity still shapes the rebound (it seeds
     * the spring) and the transition duration, but it never arms the switch by itself.
     */
    fun release(): ChapterGestureRelease {
        if (state != ChapterGestureState.DRAGGING && state != ChapterGestureState.ARMED) {
            return ChapterGestureRelease.SPRING_BACK
        }
        if (mode != ChapterGestureMode.PULL) return ChapterGestureRelease.SPRING_BACK
        return if (progress >= 1f - ARM_EPSILON) {
            ChapterGestureRelease.TRANSITION
        } else {
            ChapterGestureRelease.SPRING_BACK
        }
    }

    /** Human-readable reason for the last [release] decision (used for diagnostics/logging). */
    fun releaseReason(): String =
        if (progress >= 1f - ARM_EPSILON) "distance" else "spring"

    /** Cancelled gesture (ACTION_CANCEL): always returns, never switches. */
    fun cancelPull() {
        if (state == ChapterGestureState.DRAGGING || state == ChapterGestureState.ARMED) {
            startSpringBack(0f)
        }
    }

    // --- spring back --------------------------------------------------------

    fun startSpringBack(velocityPxPerSec: Float) {
        spring = SpringSimulation(
            x0 = rawPull,
            v0 = velocityPxPerSec,
            stiffness = config.springStiffness,
            dampingRatio = config.springDampingRatio,
        )
        state = ChapterGestureState.RETURNING
    }

    /** Advances the spring by [dtSeconds]; returns true while it is still running. */
    fun stepSpring(dtSeconds: Float): Boolean {
        if (state != ChapterGestureState.RETURNING) return false
        val s = spring ?: run {
            reset()
            return false
        }
        s.step(dtSeconds)
        if (s.x <= 0f || s.atRest) {
            reset()
            return false
        }
        rawPull = s.x
        return true
    }

    /** Current spring velocity (pull direction, px/s); used for a momentum hand-off. */
    val springVelocity: Float
        get() = spring?.v ?: 0f

    /**
     * Finger touched down again while the spring was still returning. A new touch always starts a
     * **fresh** pull measurement from the boundary, so repeated sub-threshold pulls can never
     * accumulate into an unintended chapter switch: the indicator ring must fill within ONE pull.
     */
    fun interruptSpring(): Boolean {
        if (state != ChapterGestureState.RETURNING) return false
        spring = null
        rawPull = 0f
        state = ChapterGestureState.IDLE
        return true
    }

    // --- chapter transition -------------------------------------------------

    fun startTransition(velocityPxPerSec: Float) {
        transitionFrom = effectiveDrag
        transitionTo = viewportHeight
        // A faster release finishes the spatial hand-over sooner (still inside the 250-450 ms band).
        val speed = abs(velocityPxPerSec)
        val t = (speed / config.transitionFastVelocity).coerceIn(0f, 1f)
        transitionDurationMs = config.transitionMaxDurationMs +
            (config.transitionMinDurationMs - config.transitionMaxDurationMs) * t
        transitionElapsedMs = 0f
        transitionOffset = transitionFrom
        spring = null
        state = ChapterGestureState.TRANSITIONING
    }

    /** Advances the transition by [dtMs] and returns the current displacement. */
    fun stepTransition(dtMs: Float): Float {
        if (state != ChapterGestureState.TRANSITIONING) return transitionOffset
        transitionElapsedMs += max(dtMs, 0f)
        val t = transitionProgress
        transitionOffset = transitionFrom + (transitionTo - transitionFrom) * easeOutCubic(t)
        if (t >= 1f) transitionOffset = transitionTo
        return transitionOffset
    }

    /** Clears every gesture field; the caller commits the chapter switch separately. */
    fun reset() {
        state = ChapterGestureState.IDLE
        mode = ChapterGestureMode.DISABLED
        direction = 0
        rawPull = 0f
        spring = null
        transitionOffset = 0f
        transitionElapsedMs = 0f
        transitionDurationMs = 1f
        transitionFrom = 0f
        transitionTo = 0f
    }

    // --- curves -------------------------------------------------------------

    /**
     * Progressive rubber-band resistance, defined by anchor points in (raw/threshold, progress)
     * space: the pull starts close to 1:1, gets progressively heavier as the threshold approaches,
     * and is strongly damped once armed so the page can never be dragged far past [maxDrag].
     */
    fun resistance(raw: Float): Float {
        if (raw <= 0f) return 0f
        val t = threshold
        if (t <= 0f) return 0f
        val u = raw / t
        val earlyU = config.earlyAnchorFactor.coerceIn(0.01f, 0.99f)
        val earlyG = config.earlyAnchorProgress.coerceIn(0.01f, 1f)
        val armU = config.armRawFactor.coerceAtLeast(earlyU + 0.01f)
        val maxU = config.maxRawFactor.coerceAtLeast(armU + 0.01f)
        val maxG = config.maxDragFactor.coerceAtLeast(1f)
        val g = when {
            u <= earlyU -> u * (earlyG / earlyU)
            u <= armU -> earlyG + (u - earlyU) * ((1f - earlyG) / (armU - earlyU))
            u <= maxU -> 1f + (u - armU) * ((maxG - 1f) / (maxU - armU))
            else -> maxG
        }
        return (t * g).coerceIn(0f, maxDrag)
    }

    private fun pullState(): ChapterGestureState =
        if (mode == ChapterGestureMode.PULL && progress >= 1f - ARM_EPSILON) {
            ChapterGestureState.ARMED
        } else {
            ChapterGestureState.DRAGGING
        }

    companion object {
        /** Numerical guard so the exact anchor point of the resistance curve reliably arms. */
        const val ARM_EPSILON = 1e-3f

        /** Decelerating easing for the chapter transition (fast start, soft landing). */
        fun easeOutCubic(t: Float): Float {
            val c = (1f - t.coerceIn(0f, 1f))
            return 1f - c * c * c
        }
    }
}

/**
 * Damped harmonic oscillator used for the spring-back. Integrated with fixed sub-steps so the
 * result is stable and deterministic (and therefore unit testable) regardless of frame time.
 */
class SpringSimulation(
    x0: Float,
    v0: Float,
    stiffness: Float,
    dampingRatio: Float,
) {
    var x: Float = x0
        private set
    var v: Float = v0
        private set

    private val omega = sqrt(max(stiffness, 1f))
    private val damping = 2f * max(dampingRatio, 0f) * omega

    fun step(dtSeconds: Float) {
        if (dtSeconds <= 0f) return
        // The spring advances by *wall-clock* time (sub-stepped for stability), so a slow frame
        // never stretches the spring-back: on a device dropping frames the page still returns in
        // the designed ~0.3 s instead of taking several seconds and letting repeated pulls pile up.
        val dt = dtSeconds.coerceAtMost(MAX_DT)
        val steps = (dt / MAX_SUBSTEP).toInt().coerceIn(1, MAX_SUBSTEPS)
        val h = dt / steps
        repeat(steps) {
            val a = -omega * omega * x - damping * v
            v += a * h
            x += v * h
        }
    }

    val atRest: Boolean
        get() = abs(x) < REST_OFFSET && abs(v) < REST_VELOCITY

    private companion object {
        const val MAX_DT = 0.2f
        const val MAX_SUBSTEP = 0.004f
        const val MAX_SUBSTEPS = 50
        const val REST_OFFSET = 0.75f
        const val REST_VELOCITY = 30f
    }
}
