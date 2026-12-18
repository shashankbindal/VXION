package com.vixion.fusion

/** Pure decision logic: quality gates, background leakage, score fusion, the relief and depth-veto downgrades and the 3-state verdict. */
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
     * Background-leakage gate (spec 4.2): a planar ROI inside a non-planar, measurable surrounding is a flat screen or
     * print held in front of a real scene. A diverged border fit is no evidence of a 3-D background, so it never fires.
     */
    fun leakage(geometry: GeometryEvidence): Boolean {
        val roi = geometry.roiResidualPx ?: return false
        val border = saneBorderResidualPx(geometry) ?: return false
        return border >= config.leakageBorderMinPx && roi <= config.leakageRoiMaxPx
    }

    /** The border residual when its fit can be read as evidence, else null. */
    fun saneBorderResidualPx(geometry: GeometryEvidence): Double? = geometry.borderResidualPx?.takeIf {
        homographySane(it, geometry.borderHomography, geometry.frameWidthPx, geometry.frameHeightPx)
    }

    /**
     * True when a low residual cannot be read as suspicion: the sweep moved too little for a real item with the least
     * relief seen in calibration to have risen above the suspect band. Always false when the gate is off.
     */
    fun lacksReliefEvidence(geometry: GeometryEvidence): Boolean =
        config.minTranslationForSuspicionPx?.let { geometry.lateralTranslationPx < it } ?: false

    /**
     * Decision order: quality gates, background leakage, then either the fused depth score (wDepth > 0) or the geometry
     * score. The geometry score may be refined only downwards: a suspicion on a sweep too short to support it abstains,
     * and a pass is vetoed by the depth model when [FusionConfig.depthVetoRho] is set.
     *
     * [depth] is required in the fused configuration. In the veto configuration it is optional: pass null when the model
     * was not run (it is only needed once geometry passes) and the geometry verdict stands. With depth off it is ignored.
     */
    fun decide(geometry: GeometryEvidence, depth: DepthEvidence?): Assessment {
        checkQuality(geometry)?.let { return abstain(it) }
        val roiResidual = requireNotNull(geometry.roiResidualPx) // guaranteed non-null by checkQuality
        val measured = depth.takeIf { config.useDepth }
        if (config.fusesDepth) requireNotNull(measured) { "the fused depth configuration needs depth evidence" }
        val rho = measured?.let { Spearman.rho(it.aiDepth, it.physicalDepth) }
        if (leakage(geometry)) return Assessment(Verdict.RECAPTURE_SUSPECTED, null, rho, null, backgroundLeakage = true)

        if (measured != null && config.fusesDepth) {
            if (measured.depthVariance < config.flatDepthVariance) return abstain(InsufficientReason.FLAT_SCENE)
            return verdictFor(score(roiResidual, rho ?: return abstain(InsufficientReason.DEGENERATE_CORRELATION)), rho)
        }
        val banded = verdictFor(score(roiResidual, null), rho)
        return when {
            banded.verdict == Verdict.RECAPTURE_SUSPECTED && lacksReliefEvidence(geometry) ->
                banded.copy(verdict = Verdict.INSUFFICIENT_EVIDENCE, insufficientReason = InsufficientReason.LOW_RELIEF_EVIDENCE)
            banded.verdict == Verdict.CAPTURE_CHECKS_PASSED && depthVetoes(measured, rho) ->
                banded.copy(verdict = Verdict.INSUFFICIENT_EVIDENCE, insufficientReason = InsufficientReason.DEPTH_CONTRADICTS_GEOMETRY)
            else -> banded
        }
    }

    /** A flat depth map or an undefined correlation says nothing about the scene, so only a measured low rho vetoes. */
    fun depthVetoes(depth: DepthEvidence?, rho: Double?): Boolean {
        val limit = config.depthVetoRho ?: return false
        return depth != null && rho != null && depth.depthVariance >= config.flatDepthVariance && rho < limit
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
