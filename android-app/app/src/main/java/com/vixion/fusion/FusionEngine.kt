package com.vixion.fusion

/** Pure decision logic: quality gates, flat-scene abstention, score fusion and the 3-state verdict. */
class FusionEngine(val config: FusionConfig) {

    /** Hard geometry-only gates. Run before the (expensive) depth model so failed captures skip inference. */
    fun checkQuality(geometry: GeometryEvidence): InsufficientReason? = when {
        !geometry.gyroSynchronized -> InsufficientReason.GYRO_NOT_SYNCHRONIZED
        geometry.roiKeypoints < config.minRoiKeypoints -> InsufficientReason.TOO_FEW_KEYPOINTS
        geometry.quadrantsCovered < config.minQuadrantsCovered ||
            geometry.minPointsInCoveredQuadrant < config.minPointsPerQuadrant -> InsufficientReason.POOR_SPATIAL_COVERAGE
        geometry.roiResidualPx == null -> InsufficientReason.HOMOGRAPHY_FIT_FAILED
        !homographySane(geometry.roiResidualPx, geometry.roiHomography, geometry.frameWidthPx, geometry.frameHeightPx) ->
            InsufficientReason.DEGENERATE_HOMOGRAPHY
        !geometry.lateralTranslationPx.isFinite() || geometry.lateralTranslationPx < config.minTranslationFrac * geometry.frameWidthPx -> InsufficientReason.TOO_LITTLE_TRANSLATION
        geometry.gateViolationFraction > config.maxGateViolationFraction -> InsufficientReason.TOO_MANY_GATE_VIOLATIONS
        else -> null
    }

    /** Residual bound for a [frameWidthPx] x [frameHeightPx] frame. */
    fun maxResidualPx(frameWidthPx: Int, frameHeightPx: Int): Double =
        config.maxResidualDiagonalFrac * kotlin.math.hypot(frameWidthPx.toDouble(), frameHeightPx.toDouble())

    fun maxCornerOutsidePx(frameWidthPx: Int, frameHeightPx: Int): Double =
        config.maxCornerOutsideDiagonalFrac * kotlin.math.hypot(frameWidthPx.toDouble(), frameHeightPx.toDouble())

    /**
     * True when a fit can be read as evidence: the residual is finite and physically plausible for the frame, RANSAC
     * found a real consensus, the map keeps orientation with a bounded area change, and the fitted region stays on
     * the finite side of the map near the frame. A diverged fit (e.g. a near-singular H whose inverse throws a few
     * points to thousands of px) otherwise saturates the residual term as if it were maximal 3-D evidence.
     * Mirrored by feasibility-spike `flow.homography_sane`.
     */
    fun homographySane(residualPx: Double?, stats: HomographyStats?, frameWidthPx: Int, frameHeightPx: Int): Boolean {
        if (residualPx == null || stats == null || !residualPx.isFinite()) return false
        if (residualPx < 0 || residualPx > maxResidualPx(frameWidthPx, frameHeightPx)) return false
        if (stats.inliers < config.minHomographyInliers || stats.inlierFraction < config.minHomographyInlierFrac) return false
        if (!stats.areaScale.isFinite() || stats.areaScale < 1 / config.maxHomographyAreaScale || stats.areaScale > config.maxHomographyAreaScale) return false
        if (!stats.maxLocalDistortion.isFinite() || stats.maxLocalDistortion > config.maxHomographyLocalDistortion) return false
        if (!stats.minCornerW.isFinite() || stats.minCornerW <= 0) return false
        return stats.cornerOutsidePx.isFinite() && stats.cornerOutsidePx <= maxCornerOutsidePx(frameWidthPx, frameHeightPx)
    }

    fun abstain(reason: InsufficientReason) = Assessment(Verdict.INSUFFICIENT_EVIDENCE, reason, null, null)

    /**
     * [depth] is required only when [FusionConfig.useDepth]; in the default geometry-only configuration it is ignored:
     * no flat-scene abstention, no leakage shortcut, no rho, and the score is the normalised ROI residual alone.
     */
    fun decide(geometry: GeometryEvidence, depth: DepthEvidence?): Assessment {
        checkQuality(geometry)?.let { return abstain(it) }
        val roiResidual = requireNotNull(geometry.roiResidualPx) // guaranteed non-null by checkQuality
        if (!config.useDepth) return verdictFor(score(roiResidual, null), null)
        requireNotNull(depth) { "useDepth is on: depth evidence is required" }
        if (depth.depthVariance < config.flatDepthVariance) return abstain(InsufficientReason.FLAT_SCENE)

        // A diverged border fit is no evidence of a 3-D background either: it must not trigger the leakage rule.
        val border = geometry.borderResidualPx?.takeIf {
            homographySane(it, geometry.borderHomography, geometry.frameWidthPx, geometry.frameHeightPx)
        }
        if (border != null && border >= config.leakageBorderMinPx && roiResidual <= config.leakageRoiMaxPx) {
            // Planar ROI inside a non-planar surrounding: a flat screen on a real 3D desk (spec 4.2).
            return Assessment(Verdict.RECAPTURE_SUSPECTED, null, Spearman.rho(depth.aiDepth, depth.physicalDepth), null)
        }

        val rho = Spearman.rho(depth.aiDepth, depth.physicalDepth)
            ?: return abstain(InsufficientReason.DEGENERATE_CORRELATION)
        return verdictFor(score(roiResidual, rho), rho)
    }

    /** Fused score; [rho] is null in the geometry-only configuration. A negative rank correlation adds nothing. */
    fun score(roiResidualPx: Double, rho: Double?): Double {
        val normalisedResidual = (roiResidualPx / config.residualSaturationPx).coerceIn(0.0, 1.0)
        return config.wDepth * (rho ?: 0.0).coerceIn(0.0, 1.0) + config.wGeometry * normalisedResidual
    }

    private fun verdictFor(score: Double, rho: Double?): Assessment {
        val verdict = when {
            score >= config.tauHigh -> Verdict.CAPTURE_CHECKS_PASSED
            score <= config.tauLow -> Verdict.RECAPTURE_SUSPECTED
            else -> Verdict.INSUFFICIENT_EVIDENCE
        }
        val reason = if (verdict == Verdict.INSUFFICIENT_EVIDENCE) InsufficientReason.SCORE_IN_UNCERTAIN_BAND else null
        return Assessment(verdict, reason, rho, score)
    }
}
