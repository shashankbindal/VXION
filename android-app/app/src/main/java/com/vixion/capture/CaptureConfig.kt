package com.vixion.capture

/**
 * Live-gate thresholds and sweep timing. UNCALIBRATED: tune on real phones during the feasibility spike.
 * The sweep timing values are mirrored by feasibility-spike `vixion_spike/config.py` through contracts/analysis_geometry.json.
 */
data class CaptureConfig(
    /** Minimum slide duration after the motion trigger before the user can finish. */
    val sweepDurationMs: Long = 3_000,
    /** End the slide automatically at this time if the user has not finished. */
    val maxSweepDurationMs: Long = 8_000,
    /** No keyframe before this long after the first analysis frame (camera AE/AF/OIS settle after the stream starts). */
    val keyframeWarmupMs: Long = 500,
    /** Give up looking for a sharp, steady keyframe after this long. */
    val keyframeTimeoutMs: Long = 6_000,
    /**
     * Motion start trigger: the sweep clock starts when median gyro-compensated horizontal motion from the
     * keyframe reaches this fraction of the frame width (0.02 of 480 px = 9.6 px). Until then the user may hold still.
     */
    val motionStartFrac: Double = 0.02,
    /** On-screen median horizontal displacement for the guided finish (60 px at 480 px wide). */
    val slideTargetFrac: Double = 0.125,
    /** Abstain with "no sideways motion" when the motion trigger has not fired this long after the keyframe. */
    val motionStartTimeoutMs: Long = 5_000,
    /** Angular speed above which the user is tilting instead of sliding sideways (rad/s). */
    val maxAngularSpeedRadPerS: Double = 0.35,
    /** ROI flow speed, as ROI widths per second, above which the sweep is too fast. */
    val maxFlowRoiWidthsPerS: Double = 1.5,
    /** Variance of the Laplacian over the ROI below which the frame is considered blurry. */
    val minLaplacianVariance: Double = 60.0,
    val targetFps: Int = 60,
    /** Calibration Recorder: clips stop by themselves after this long; the user may stop earlier with "Stop". */
    val recorderMaxDurationMs: Long = 12_000,
) {
    init {
        require(sweepDurationMs in MIN_SWEEP_MS..MAX_SWEEP_MS) { "sweep must last 1.5-4 s" }
        require(motionStartFrac > 0 && slideTargetFrac < 0.5 && motionStartFrac < slideTargetFrac) {
            "motion start and slide target must be increasing fractions of frame width below 0.5"
        }
        require(maxSweepDurationMs >= sweepDurationMs) { "the slide cap must allow the minimum slide" }
        require(recorderMaxDurationMs >= maxSweepDurationMs + RECORDER_START_SLACK_MS) {
            "a recorder clip must allow both the lead-in and the full slide"
        }
    }

    fun canFinishSlide(elapsedMs: Long): Boolean = elapsedMs >= sweepDurationMs

    fun shouldFinishSlide(elapsedMs: Long, finishRequested: Boolean, targetReached: Boolean = false): Boolean =
        elapsedMs >= maxSweepDurationMs || (canFinishSlide(elapsedMs) && (finishRequested || targetReached))

    /** Earliest moment the Recorder's manual stop is allowed: a clip shorter than this cannot contain a sweep. */
    val recorderMinDurationMs: Long get() = sweepDurationMs + RECORDER_START_SLACK_MS

    companion object {
        const val MIN_SWEEP_MS = 1_500L
        const val MAX_SWEEP_MS = 4_000L
        /** Time for the keyframe and the motion trigger at the start of a recorded clip. */
        const val RECORDER_START_SLACK_MS = 1_500L
    }
}
