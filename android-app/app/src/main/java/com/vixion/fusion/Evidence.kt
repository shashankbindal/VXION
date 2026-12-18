package com.vixion.fusion

/**
 * Sanity measurements of one RANSAC homography fit (computed by geometry `Residuals.homographyStats`, mirrored by
 * feasibility-spike `flow.homography_stats`). A fit that fails them is not evidence of anything: see
 * [FusionEngine.homographySane].
 */
data class HomographyStats(
    /** Pairs whose forward transfer error |H a - p| is at most the RANSAC threshold. */
    val inliers: Int,
    val points: Int,
    /** Local area scale det(H) / w_c^3 at the centre of the fitted region; negative = orientation flip. NaN if undefined. */
    val areaScale: Double,
    /** Smallest homogeneous w over the region's corners divided by w at its centre; <= 0 = the region maps through infinity. */
    val minCornerW: Double,
    /** Largest distance (px) by which a mapped region corner lies outside the analysis frame; 0 inside, +Inf if unmappable. */
    val cornerOutsidePx: Double,
    /** Worst local Jacobian distortion (squared Frobenius norm divided by absolute determinant). */
    val maxLocalDistortion: Double,
) {
    val inlierFraction: Double get() = if (points == 0) 0.0 else inliers.toDouble() / points
}

/** Geometry measurements from one sweep. Plain data: this package has no Android or OpenCV dependency. */
data class GeometryEvidence(
    val roiKeypoints: Int,
    val quadrantsCovered: Int,
    /** Smallest per-quadrant keypoint count among the covered quadrants (0 when none). */
    val minPointsInCoveredQuadrant: Int,
    /** Median translational parallax over ROI keypoints, in pixels of a frame [frameWidthPx] wide. */
    val lateralTranslationPx: Double,
    val frameWidthPx: Int,
    val frameHeightPx: Int,
    /** Mean symmetric transfer residual of the RANSAC homography over ROI keypoints, in pixels. Null if unfit. */
    val roiResidualPx: Double?,
    /** Same residual over keypoints outside the ROI; null when too few were tracked. */
    val borderResidualPx: Double?,
    val gyroSynchronized: Boolean,
    /** Fraction of sweep frames that raised the tilt or too-fast live gate. */
    val gateViolationFraction: Double,
    /** Keypoints per ROI quadrant (row-major: top-left, top-right, bottom-left, bottom-right); empty when unknown. */
    val quadrantCounts: List<Int> = emptyList(),
    /** Sanity measurements of the ROI fit behind [roiResidualPx]; null when there was no fit. */
    val roiHomography: HomographyStats? = null,
    /** Sanity measurements of the border fit behind [borderResidualPx]; null when there was no fit. */
    val borderHomography: HomographyStats? = null,
) {
    /** Diagonal of the analysis frame, the scale every homography sanity bound is a fraction of. */
    val frameDiagonalPx: Double get() = kotlin.math.hypot(frameWidthPx.toDouble(), frameHeightPx.toDouble())
}

/** Depth-model measurements at the ROI keypoints. [aiDepth] and [physicalDepth] are index-aligned. */
class DepthEvidence(
    val aiDepth: DoubleArray,
    val physicalDepth: DoubleArray,
    /** Variance of [aiDepth] after the 2-98 percentile normalisation of the depth map. */
    val depthVariance: Double,
) {
    companion object {
        fun of(aiDepth: DoubleArray, physicalDepth: DoubleArray): DepthEvidence {
            require(aiDepth.size == physicalDepth.size) { "depth samples must be index-aligned" }
            val mean = aiDepth.average()
            val variance = if (aiDepth.isEmpty()) 0.0 else aiDepth.sumOf { (it - mean) * (it - mean) } / aiDepth.size
            return DepthEvidence(aiDepth, physicalDepth, variance)
        }
    }
}

data class Assessment(
    val verdict: Verdict,
    val insufficientReason: InsufficientReason?,
    val spearmanRho: Double?,
    /** Fused score S, present only when the capture was actually scored. */
    val score: Double?,
    /** True when the verdict came from the background-leakage gate (planar item inside a non-planar surrounding). */
    val backgroundLeakage: Boolean = false,
)
