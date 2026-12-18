package com.vixion.capture

/**
 * What the user should be told right now. Ordered by priority: the first applicable hint wins. The last two describe
 * the pace of the slide itself and are only given once the sweep is waiting for, or already in, the sideways movement.
 */
enum class Coaching { GOOD, DONT_TILT, MOVE_SLOWER, TOO_DARK, TOO_BLURRY, KEEP_ITEM_IN_BOX, DONT_SWING_AROUND, START_SLIDING, SLIDE_FURTHER }

/** Where the slide is, for pace hints. [progress] is the covered share of the slide target (0..1). */
data class SlidePace(val stage: SweepStage, val elapsedMs: Long, val progress: Double)

/** Instantaneous measurements for one frame. The tracking fields are null until tracking has started. */
data class GateInput(
    val angularSpeedRadPerS: Double,
    val roiFlowWidthsPerS: Double?,
    val laplacianVariance: Double,
    val meanLuma: Double,
    /** Surviving ROI tracks divided by the tracker's minimum; below 1 the sweep can no longer be assessed. */
    val trackMargin: Double? = null,
    /** Gyro rotation accumulated since the keyframe, in degrees; null until tracking has started. */
    val rotationDeg: Double? = null,
    val pace: SlidePace? = null,
)

/** Pure live-gate decision, so wording rules are testable without a camera. */
object CoachingGate {

    /** The gyro-only part of the gates: usable wherever no image stream is analysed. */
    fun isTilting(angularSpeedRadPerS: Double, config: CaptureConfig): Boolean = angularSpeedRadPerS > config.maxAngularSpeedRadPerS

    fun evaluate(input: GateInput, config: CaptureConfig): Coaching = when {
        isTilting(input.angularSpeedRadPerS, config) -> Coaching.DONT_TILT
        (input.roiFlowWidthsPerS ?: 0.0) > config.maxFlowRoiWidthsPerS -> Coaching.MOVE_SLOWER
        input.meanLuma < config.minMeanLuma -> Coaching.TOO_DARK
        input.laplacianVariance < config.minLaplacianVariance -> Coaching.TOO_BLURRY
        (input.trackMargin ?: Double.MAX_VALUE) < config.warnTrackMargin -> Coaching.KEEP_ITEM_IN_BOX
        (input.rotationDeg ?: 0.0) > config.swingHintDeg -> Coaching.DONT_SWING_AROUND
        else -> paceHint(input.pace, config) ?: Coaching.GOOD
    }

    private fun paceHint(pace: SlidePace?, config: CaptureConfig): Coaching? = when {
        pace == null -> null
        pace.stage == SweepStage.WAITING_FOR_MOTION && pace.elapsedMs >= config.startHintMs -> Coaching.START_SLIDING
        // At the pace so far, the slide target would not be reached before the time cap.
        pace.stage == SweepStage.SWEEPING && pace.elapsedMs >= config.paceCheckAfterMs &&
            pace.progress * config.maxSweepDurationMs < pace.elapsedMs -> Coaching.SLIDE_FURTHER
        else -> null
    }

    /** Tilt and speed violations count against the capture; the other hints only guide or block keyframe selection. */
    fun countsAsViolation(coaching: Coaching): Boolean = coaching == Coaching.DONT_TILT || coaching == Coaching.MOVE_SLOWER
}
