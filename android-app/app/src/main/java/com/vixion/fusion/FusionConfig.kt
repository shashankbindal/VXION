package com.vixion.fusion

/**
 * Every threshold and weight used by [FusionEngine], in one place.
 *
 * Fusion constants (wDepth, wGeometry, residualSaturationPx, tauLow, tauHigh): PRELIMINARY calibration v1 - 8
 * calibration clips, one replay screen, one phone, no sanity clips yet. Source of truth: contracts/calibration_v1.json
 * (FusionConfigCalibrationTest asserts these defaults equal it; the Python defaults are asserted against it too).
 * Default operating point is geometry-only: [useDepth] is false, the depth model is not run at sweep time and the
 * score is the normalised ROI homography residual alone. [WITH_DEPTH] is the tuned geometry+depth preset and
 * [WITH_DEPTH_VETO] keeps the geometry score and lets depth only downgrade a pass.
 *
 * All other thresholds (quality gates, homography sanity, leakage) are retained / UNCALIBRATED: they were not tuned
 * on the calibration clips. Do not report accuracy figures from them.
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
    /** Run the depth model and use depth correlation / flat-scene abstention / leakage rule. Off by default (w1 = 0). */
    val useDepth: Boolean = false,
    val wDepth: Double = 0.0,
    val wGeometry: Double = 1.0,
    /** Residual (px) at or above which the normalised planar residual saturates at 1. */
    val residualSaturationPx: Double = 4.0,
    val tauHigh: Double = 0.627387774158304,
    val tauLow: Double = 0.48447666974732795,
    /**
     * Smallest ROI residual per px of lateral translation that a real calibration clip showed (geometry-only score).
     * A low residual only raises RECAPTURE_SUSPECTED when the sweep moved far enough that a real item with that little
     * relief would still have risen above [tauLow]; otherwise the capture abstains. 0 switches the gate off.
     */
    val minReliefRatio: Double = 0.048117921749654284,
    /**
     * Depth veto (needs [useDepth] and [wDepth] = 0): a geometry pass becomes INSUFFICIENT_EVIDENCE when the depth rank
     * correlation is defined, the depth map is not flat and rho is below this. Depth never creates a pass.
     */
    val depthVetoRho: Double? = null,

    // --- anti-background-leakage (spec 4.2) ---
    /** Flag a flat item on a real 3D background: border residual >= this while ROI residual <= [leakageRoiMaxPx]. */
    val leakageBorderMinPx: Double = 4.0,
    val leakageRoiMaxPx: Double = 1.0,
) {
    /** True when depth enters the score (the fused configuration), as opposed to geometry-only or veto-only. */
    val fusesDepth: Boolean get() = useDepth && wDepth > 0

    /** Lateral translation (px) below which a low residual cannot raise a suspicion; null when the gate is off. */
    val minTranslationForSuspicionPx: Double? get() = if (minReliefRatio > 0 && !fusesDepth) tauLow * residualSaturationPx / minReliefRatio else null

    init {
        require(wDepth >= 0 && wGeometry >= 0) { "weights must be non-negative" }
        require(kotlin.math.abs(wDepth + wGeometry - 1.0) < 1e-9) { "weights must sum to 1" }
        require(tauLow <= tauHigh) { "tauLow must not exceed tauHigh" }
        require(useDepth || wDepth == 0.0) { "a non-zero depth weight needs useDepth" }
        require(residualSaturationPx > 0) { "residualSaturationPx must be positive" }
        require(maxResidualDiagonalFrac > 0 && maxCornerOutsideDiagonalFrac >= 0) { "homography bounds must be positive" }
        require(minHomographyInliers >= 4 && minHomographyInlierFrac in 0.0..1.0) { "homography consensus out of range" }
        require(maxHomographyLocalDistortion.isFinite() && maxHomographyLocalDistortion >= 2)
        require(maxHomographyAreaScale > 1) { "maxHomographyAreaScale must exceed 1" }
        require(minReliefRatio.isFinite() && minReliefRatio >= 0) { "minReliefRatio must be non-negative" }
        require(depthVetoRho == null || (useDepth && wDepth == 0.0)) { "a depth veto needs useDepth and a zero depth weight" }
    }

    companion object {
        /** Tuned geometry + depth operating point (calibration_v1.json `geometry_depth`); needs the ONNX depth model. */
        val WITH_DEPTH = FusionConfig(
            useDepth = true, wDepth = 0.8, wGeometry = 0.2, residualSaturationPx = 8.0,
            tauHigh = 0.4936003353901077, tauLow = 0.2810947161329349, minReliefRatio = 0.0,
        )

        /** Geometry-only score and verdicts, plus a depth veto (calibration_v1.json `geometry_depth_veto`); needs the ONNX model. */
        val WITH_DEPTH_VETO = FusionConfig(useDepth = true, depthVetoRho = 0.24043360381939097)
    }
}
