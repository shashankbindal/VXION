package com.vixion.fusion

/**
 * Every threshold and weight used by [FusionEngine], in one place.
 *
 * UNCALIBRATED until feasibility-spike results: the defaults below are neutral placeholders chosen so the
 * pipeline is exercisable, NOT measured operating points. Do not report any accuracy figure derived from them.
 * Replace them with values tuned on the calibration split of the feasibility spike / held-out evaluation.
 */
data class FusionConfig(
    // --- quality gates ---
    /** Minimum tracked keypoints inside the claimed-item ROI (spec 4.4 suggests ~30). */
    val minRoiKeypoints: Int = 30,
    /** ROI quadrants that must each hold at least [minPointsPerQuadrant] keypoints (spike: all 4 with >= 5). */
    val minQuadrantsCovered: Int = 4,
    val minPointsPerQuadrant: Int = 5,
    /** Minimum median translational parallax as a fraction of frame width, so rotation / static holds are rejected. */
    val minTranslationFrac: Double = 0.02,
    /** Largest tolerated share of sweep frames that triggered a live "tilt" or "too fast" gate. */
    val maxGateViolationFraction: Double = 0.4,
    /** Flat-scene abstention: variance of normalised AI depth at ROI keypoints below this means "abstain". */
    val flatDepthVariance: Double = 0.01,

    // --- homography sanity (DEGENERATE_HOMOGRAPHY): a diverged RANSAC fit is not 3-D evidence. These are physical
    //     plausibility bounds derived from the analysis frame, not tuned operating points; see PORTING_NOTES.md. ---
    /** A mean residual above this fraction of the frame diagonal (0.125 x 800 = 100 px) cannot come from a sane fit. */
    val maxResidualDiagonalFrac: Double = 0.125,
    /** RANSAC consensus: at least this many pairs within the RANSAC threshold (twice the 4-point minimal sample)... */
    val minHomographyInliers: Int = 8,
    /** ...and at least this fraction of all pairs. */
    val minHomographyInlierFrac: Double = 0.05,
    /** Local area scale det(H)/w^3 at the region centre must lie in [1/x, x]; <= 0 is an orientation flip. */
    val maxHomographyAreaScale: Double = 4.0,
    /** Local Jacobian condition number at sampled points must stay <= 10 (10 + 1/10 in the distortion measure). */
    val maxHomographyLocalDistortion: Double = 10.1,
    /** Mapped corners of the fitted region may lie at most this fraction of the frame diagonal outside the frame. */
    val maxCornerOutsideDiagonalFrac: Double = 0.25,

    // --- fusion score S = wDepth * clip(rho, 0, 1) + wGeometry * normalisedResidual (spike scoring.fused_score) ---
    val wDepth: Double = 0.5,
    val wGeometry: Double = 0.5,
    /** Residual (px) at or above which the normalised planar residual saturates at 1. */
    val residualSaturationPx: Double = 6.0,
    val tauHigh: Double = 0.6,
    val tauLow: Double = 0.3,

    // --- anti-background-leakage (spec 4.2) ---
    /** Flag a flat item on a real 3D background: border residual >= this while ROI residual <= [leakageRoiMaxPx]. */
    val leakageBorderMinPx: Double = 4.0,
    val leakageRoiMaxPx: Double = 1.0,
) {
    init {
        require(wDepth >= 0 && wGeometry >= 0) { "weights must be non-negative" }
        require(kotlin.math.abs(wDepth + wGeometry - 1.0) < 1e-9) { "weights must sum to 1" }
        require(tauLow <= tauHigh) { "tauLow must not exceed tauHigh" }
        require(residualSaturationPx > 0) { "residualSaturationPx must be positive" }
        require(maxResidualDiagonalFrac > 0 && maxCornerOutsideDiagonalFrac >= 0) { "homography bounds must be positive" }
        require(minHomographyInliers >= 4 && minHomographyInlierFrac in 0.0..1.0) { "homography consensus out of range" }
        require(maxHomographyLocalDistortion.isFinite() && maxHomographyLocalDistortion >= 2)
        require(maxHomographyAreaScale > 1) { "maxHomographyAreaScale must exceed 1" }
    }
}
