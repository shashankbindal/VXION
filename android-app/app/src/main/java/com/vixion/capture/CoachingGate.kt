package com.vixion.capture

/** What the user should be told right now. Ordered by priority: the first applicable hint wins. */
enum class Coaching { GOOD, DONT_TILT, MOVE_SLOWER, TOO_BLURRY }

/** Instantaneous measurements for one frame. [roiFlowWidthsPerS] is null until tracking has started. */
data class GateInput(
    val angularSpeedRadPerS: Double,
    val roiFlowWidthsPerS: Double?,
    val laplacianVariance: Double,
)

/** Pure live-gate decision, so wording rules are testable without a camera. */
object CoachingGate {

    /** The gyro-only part of the gates: usable wherever no image stream is analysed. */
    fun isTilting(angularSpeedRadPerS: Double, config: CaptureConfig): Boolean = angularSpeedRadPerS > config.maxAngularSpeedRadPerS

    fun evaluate(input: GateInput, config: CaptureConfig): Coaching = when {
        isTilting(input.angularSpeedRadPerS, config) -> Coaching.DONT_TILT
        (input.roiFlowWidthsPerS ?: 0.0) > config.maxFlowRoiWidthsPerS -> Coaching.MOVE_SLOWER
        input.laplacianVariance < config.minLaplacianVariance -> Coaching.TOO_BLURRY
        else -> Coaching.GOOD
    }

    /** Tilt and speed violations count against the capture; blur only blocks keyframe selection. */
    fun countsAsViolation(coaching: Coaching): Boolean = coaching == Coaching.DONT_TILT || coaching == Coaching.MOVE_SLOWER
}
