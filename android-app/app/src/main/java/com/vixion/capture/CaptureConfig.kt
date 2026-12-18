package com.vixion.capture

/**
 * Live-gate thresholds and sweep timing. UNCALIBRATED: tune on real phones during the feasibility spike. The live guidance
 * thresholds (brightness, track margin, pace, finish share) are first estimates, not measured on a set of users.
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
    /**
     * Advisory only: cumulative gyro rotation since the keyframe above which the user is asked to slide instead of
     * swinging the phone around the item. It never blocks or fails a capture. 40 deg sits above every replay clip
     * (4-12 deg) and above all but one real clip (23-35 deg, one at 48 deg), so it fires rarely; it is not a fraud
     * threshold, because real hand-held slides rotate as much as replays do.
     */
    val swingHintDeg: Double = 40.0,
    /** ROI flow speed, as ROI widths per second, above which the sweep is too fast. */
    val maxFlowRoiWidthsPerS: Double = 1.5,
    /** Variance of the Laplacian over the ROI below which the frame is considered blurry. */
    val minLaplacianVariance: Double = 60.0,
    /** Mean ROI brightness (0-255) below which the scene is too dark to track reliably. */
    val minMeanLuma: Double = 40.0,
    /** Warn "keep the item in the box" when surviving ROI tracks fall below this multiple of the tracker's minimum. */
    val warnTrackMargin: Double = 1.5,
    /** Tell the user to start sliding when the sideways movement has not begun this long after the hold. */
    val startHintMs: Long = 2_000,
    /** From this long into the slide, warn when the pace so far would not reach the target before the time cap. */
    val paceCheckAfterMs: Long = 2_000,
    /**
     * Share of the slide target that must be covered before the manual finish is offered, so a user cannot end a
     * sweep that is too short to be assessed. 0.7 of the 60 px target (42 px) matches the shortest sweep the low-relief
     * gate accepts as suspicion (40.3 px of lateral translation). The movement target and the time cap still end it.
     */
    val minFinishProgress: Double = 0.7,
    val targetFps: Int = 60,
    /** Calibration Recorder: clips stop by themselves after this long; the user may stop earlier with "Stop". */
    val recorderMaxDurationMs: Long = 12_000,
) {
    init {
        require(sweepDurationMs in MIN_SWEEP_MS..MAX_SWEEP_MS) { "sweep must last 1.5-4 s" }
        require(motionStartFrac > 0 && slideTargetFrac < 0.5 && motionStartFrac < slideTargetFrac) {
            "motion start and slide target must be increasing fractions of frame width below 0.5"
        }
        require(minFinishProgress > 0 && minFinishProgress <= 1) { "the finish share must be within (0, 1]" }
        require(maxSweepDurationMs >= sweepDurationMs) { "the slide cap must allow the minimum slide" }
        require(recorderMaxDurationMs >= maxSweepDurationMs + RECORDER_START_SLACK_MS) {
            "a recorder clip must allow both the lead-in and the full slide"
        }
    }

    /** [progress] is the share of the slide target covered so far; the default 1 checks the time alone. */
    fun canFinishSlide(elapsedMs: Long, progress: Double = 1.0): Boolean = elapsedMs >= sweepDurationMs && progress >= minFinishProgress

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
