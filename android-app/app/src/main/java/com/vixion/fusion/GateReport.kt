package com.vixion.fusion

import java.util.Locale

/** One decision step of [FusionEngine], in the order the engine applies them. */
enum class GateId {
    GYRO_SYNC,
    ROI_KEYPOINTS,
    QUADRANT_COVERAGE,
    HOMOGRAPHY,
    HOMOGRAPHY_SANITY,
    TRANSLATION,
    GATE_VIOLATIONS,
    BACKGROUND_LEAKAGE,
    DEPTH_VARIANCE,
    DEPTH_CORRELATION,
    RELIEF_EVIDENCE,
    FUSED_SCORE,
    DEPTH_VETO,
}

/** Outcome of a check: [passed] is null when it was never evaluated because an earlier check already decided. */
data class GateCheck(val id: GateId, val passed: Boolean?, val measured: String, val required: String)

/**
 * The measured value against the threshold for every check the engine runs, so an INSUFFICIENT_EVIDENCE result says
 * exactly which gate stopped it and by how much. Built from the same expressions as [FusionEngine.checkQuality] and
 * [FusionEngine.decide]; FusionEngineTest asserts the first failure always matches the engine's reason.
 */
object GateReport {

    fun build(config: FusionConfig, geometry: GeometryEvidence, depth: DepthEvidence?, assessment: Assessment): List<GateCheck> {
        val checks = ArrayList<GateCheck>()
        var decided = false
        fun add(id: GateId, passed: Boolean?, measured: String, required: String) {
            checks += GateCheck(id, if (decided) null else passed, measured, required)
            if (!decided && passed == false) decided = true
        }

        add(GateId.GYRO_SYNC, geometry.gyroSynchronized, if (geometry.gyroSynchronized) "REALTIME clock" else "clock unknown", "camera on gyro clock")
        add(GateId.ROI_KEYPOINTS, geometry.roiKeypoints >= config.minRoiKeypoints, "${geometry.roiKeypoints}", ">= ${config.minRoiKeypoints}")
        val coverageOk = geometry.quadrantsCovered >= config.minQuadrantsCovered && geometry.minPointsInCoveredQuadrant >= config.minPointsPerQuadrant
        val q = geometry.quadrantCounts
        val perQuadrant = if (q.size == 4) " [TL ${q[0]} TR ${q[1]} BL ${q[2]} BR ${q[3]}]" else ""
        add(
            GateId.QUADRANT_COVERAGE,
            coverageOk,
            "${geometry.quadrantsCovered}/4 quadrants, weakest ${geometry.minPointsInCoveredQuadrant} pts$perQuadrant",
            "${config.minQuadrantsCovered}/4 quadrants, each >= ${config.minPointsPerQuadrant} pts",
        )
        add(GateId.HOMOGRAPHY, geometry.roiResidualPx != null, geometry.roiResidualPx?.let { "residual %.2f px".f(it) } ?: "fit failed", "homography fit (>= 4 pts)")
        val engine = FusionEngine(config)
        val w = geometry.frameWidthPx
        val h = geometry.frameHeightPx
        add(
            GateId.HOMOGRAPHY_SANITY,
            engine.homographySane(geometry.roiResidualPx, geometry.roiHomography, w, h),
            homographyMeasured(geometry.roiResidualPx, geometry.roiHomography),
            "residual 0–%.1f px; inliers >= %d and >= %.0f%%; area x%.2f–%.2f; distortion <= %.1f; corner w > 0; corners <= %.0f px outside".f(
                engine.maxResidualPx(w, h), config.minHomographyInliers, config.minHomographyInlierFrac * 100,
                1 / config.maxHomographyAreaScale, config.maxHomographyAreaScale, config.maxHomographyLocalDistortion, engine.maxCornerOutsidePx(w, h),
            ),
        )

        val minTranslation = config.minTranslationFrac * geometry.frameWidthPx
        add(
            GateId.TRANSLATION,
            geometry.lateralTranslationPx.isFinite() && geometry.lateralTranslationPx >= minTranslation,
            "%.1f px (%.3f of width)".f(geometry.lateralTranslationPx, geometry.lateralTranslationPx / geometry.frameWidthPx.coerceAtLeast(1)),
            ">= %.1f px (%.3f)".f(minTranslation, config.minTranslationFrac),
        )
        add(
            GateId.GATE_VIOLATIONS,
            geometry.gateViolationFraction <= config.maxGateViolationFraction,
            "%.0f%% of frames tilted/too fast".f(geometry.gateViolationFraction * 100),
            "<= %.0f%%".f(config.maxGateViolationFraction * 100),
        )

        val leaking = engine.leakage(geometry)
        add(GateId.BACKGROUND_LEAKAGE, !leaking, leakageMeasured(geometry, engine), "not (border >= %.1f px with ROI <= %.1f px)".f(config.leakageBorderMinPx, config.leakageRoiMaxPx))

        val rho = assessment.spearmanRho
        val score = assessment.score
        if (config.fusesDepth) {
            if (depth == null) {
                // The depth model is only run once every geometry gate passed.
                add(GateId.DEPTH_VARIANCE, null, "not run", ">= %.3f".f(config.flatDepthVariance))
                add(GateId.DEPTH_CORRELATION, null, "not run", "defined")
            } else {
                add(GateId.DEPTH_VARIANCE, depth.depthVariance >= config.flatDepthVariance, "%.4f".f(depth.depthVariance), ">= %.3f".f(config.flatDepthVariance))
                add(GateId.DEPTH_CORRELATION, rho != null, rho?.let { "rho %.3f".f(it) } ?: "undefined", "defined")
            }
        } else {
            // Depth is not part of the score here: its numbers are shown when it ran, but only DEPTH_VETO can act on them.
            add(GateId.DEPTH_VARIANCE, null, depth?.let { "%.4f".f(it.depthVariance) } ?: depthNotComputed(config), "only a non-flat map can veto")
            add(GateId.DEPTH_CORRELATION, null, rho?.let { "rho %.3f".f(it) } ?: depthNotComputed(config), "only a defined rho can veto")
        }

        val neededPx = config.minTranslationForSuspicionPx
        add(
            GateId.RELIEF_EVIDENCE,
            neededPx?.let { assessment.insufficientReason != InsufficientReason.LOW_RELIEF_EVIDENCE },
            neededPx?.let { "%.1f px lateral translation".f(geometry.lateralTranslationPx) } ?: "not used",
            neededPx?.let { ">= %.1f px for a low residual to raise suspicion".f(it) } ?: "not used",
        )

        val scoreText = score?.let {
            if (config.fusesDepth) {
                val normalised = ((geometry.roiResidualPx ?: 0.0) / config.residualSaturationPx).coerceIn(0.0, 1.0)
                "S %.3f = %.2f x rho+ %.2f + %.2f x residual %.2f".f(it, config.wDepth, (rho ?: 0.0).coerceIn(0.0, 1.0), config.wGeometry, normalised)
            } else {
                "S %.3f = residual %.2f px / %.1f px, clipped".f(it, geometry.roiResidualPx ?: 0.0, config.residualSaturationPx)
            }
        } ?: "not computed"
        add(GateId.FUSED_SCORE, score?.let { it >= config.tauHigh }, scoreText, ">= %.3f pass, <= %.3f suspect".f(config.tauHigh, config.tauLow))

        val limit = config.depthVetoRho
        add(
            GateId.DEPTH_VETO,
            if (limit == null || depth == null) null else assessment.insufficientReason != InsufficientReason.DEPTH_CONTRADICTS_GEOMETRY,
            when {
                limit == null -> "not used"
                depth == null -> "not run (geometry did not pass)"
                rho == null || depth.depthVariance < config.flatDepthVariance -> "depth uninformative: cannot veto"
                else -> "rho %.3f".f(rho)
            },
            limit?.let { "rho >= %.3f or depth uninformative".f(it) } ?: "not used",
        )
        return checks
    }

    private fun depthNotComputed(config: FusionConfig) = if (config.useDepth) "not run (geometry did not pass)" else "not computed (depth off)"

    private fun leakageMeasured(geometry: GeometryEvidence, engine: FusionEngine): String {
        val roi = geometry.roiResidualPx ?: return "no ROI fit"
        return engine.saneBorderResidualPx(geometry)?.let { "border %.2f px, ROI %.2f px".f(it, roi) } ?: "ROI %.2f px, no sane border fit".f(roi)
    }

    /** Every sanity measurement of a fit in one line, e.g. for the 2776.9 px case that used to pass as maximal evidence. */
    fun homographyMeasured(residualPx: Double?, stats: HomographyStats?): String {
        val residual = when {
            residualPx == null -> "no fit"
            !residualPx.isFinite() -> "residual non-finite"
            else -> "residual %.1f px".f(residualPx)
        }
        if (stats == null) return "$residual; fit statistics unavailable"
        return "%s; inliers %d/%d (%.0f%%); area x%.2f; distortion %.2f; corner w %.2f; corners %.0f px outside".f(
            residual, stats.inliers, stats.points, stats.inlierFraction * 100, stats.areaScale, stats.maxLocalDistortion, stats.minCornerW, stats.cornerOutsidePx,
        )
    }

    /** The first check that failed, i.e. the one that decided an abstention or suspicion. */
    fun firstFailure(checks: List<GateCheck>): GateCheck? = checks.firstOrNull { it.passed == false }

    /** One line per check for logcat. */
    fun toLog(checks: List<GateCheck>): String = checks.joinToString("; ") {
        val mark = when (it.passed) { true -> "PASS"; false -> "FAIL"; null -> "skip" }
        "${it.id} $mark measured=${it.measured} need=${it.required}"
    }

    private fun String.f(vararg args: Any): String = String.format(Locale.US, this, *args)
}
