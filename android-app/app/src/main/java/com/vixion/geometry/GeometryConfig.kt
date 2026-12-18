package com.vixion.geometry

/**
 * Tracking parameters, mirroring feasibility-spike `vixion_spike/config.py` (see PORTING_NOTES.md) so thresholds
 * calibrated there transfer. UNCALIBRATED: tune on the feasibility-spike captures together with FusionConfig.
 */
data class GeometryConfig(
    /** ROI side as a fraction of each frame dimension, centred: 0.5 is the spike's box (0.25, 0.25, 0.5, 0.5). */
    val roiFraction: Double = 0.5,
    val maxRoiCorners: Int = 300,
    val maxBorderCorners: Int = 300,
    val cornerQuality: Double = 0.01,
    val cornerMinDistancePx: Double = 7.0,
    val lkWindowPx: Double = 21.0,
    val lkPyramidLevels: Int = 3,
    /** Forward-backward consistency: tracks whose round trip drifts this far or more are dropped. */
    val maxForwardBackwardErrorPx: Double = 1.0,
    val ransacReprojThresholdPx: Double = 2.0,
    /** Border residual is only reported when at least this many border keypoints survive. */
    val minBorderKeypoints: Int = 15,
)
