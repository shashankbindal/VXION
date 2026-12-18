package com.vixion.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gate report must name exactly the gate the engine abstained on, never a different one. */
class GateReportTest {
    private val config = FusionConfig(useDepth = true, wDepth = 0.5, wGeometry = 0.5, residualSaturationPx = 6.0, tauHigh = 0.6, tauLow = 0.3)
    private val engine = FusionEngine(config)

    private fun geometry(
        keypoints: Int = 60,
        quadrants: Int = 4,
        minPerQuadrant: Int = 10,
        translation: Double = 20.0,
        roiResidual: Double? = 5.0,
        borderResidual: Double? = null,
        synced: Boolean = true,
        violations: Double = 0.0,
        roiStats: HomographyStats? = SANE,
    ) = GeometryEvidence(
        keypoints, quadrants, minPerQuadrant, translation, 480, 640, roiResidual, borderResidual, synced, violations, listOf(10, 12, 15, 23),
        roiHomography = roiStats,
    )

    private companion object {
        val SANE = HomographyStats(inliers = 40, points = 60, areaScale = 1.02, minCornerW = 0.97, cornerOutsidePx = 0.0, maxLocalDistortion = 2.0)
    }

    private val physical = DoubleArray(30) { it.toDouble() }
    private val agreeing = DepthEvidence.of(DoubleArray(30) { it / 30.0 }, physical)
    private val flat = DepthEvidence.of(DoubleArray(30) { 0.9 + it * 1e-5 }, physical)

    private val expected = mapOf(
        InsufficientReason.GYRO_NOT_SYNCHRONIZED to GateId.GYRO_SYNC,
        InsufficientReason.TOO_FEW_KEYPOINTS to GateId.ROI_KEYPOINTS,
        InsufficientReason.POOR_SPATIAL_COVERAGE to GateId.QUADRANT_COVERAGE,
        InsufficientReason.TOO_LITTLE_TRANSLATION to GateId.TRANSLATION,
        InsufficientReason.TOO_MANY_GATE_VIOLATIONS to GateId.GATE_VIOLATIONS,
        InsufficientReason.HOMOGRAPHY_FIT_FAILED to GateId.HOMOGRAPHY,
        InsufficientReason.DEGENERATE_HOMOGRAPHY to GateId.HOMOGRAPHY_SANITY,
        InsufficientReason.FLAT_SCENE to GateId.DEPTH_VARIANCE,
        InsufficientReason.SCORE_IN_UNCERTAIN_BAND to GateId.FUSED_SCORE,
    )

    private fun report(g: GeometryEvidence, d: DepthEvidence?): Pair<Assessment, List<GateCheck>> {
        val failure = engine.checkQuality(g)
        val assessment = if (failure != null) engine.abstain(failure) else engine.decide(g, checkNotNull(d))
        return assessment to GateReport.build(config, g, if (failure != null) null else d, assessment)
    }

    @Test fun firstFailureMatchesTheEngineReason() {
        val cases = listOf(
            geometry(synced = false) to agreeing,
            geometry(keypoints = 10) to agreeing,
            geometry(quadrants = 3) to agreeing,
            geometry(minPerQuadrant = 2) to agreeing,
            geometry(translation = 1.0) to agreeing,
            geometry(violations = 0.9) to agreeing,
            geometry(roiResidual = null) to agreeing,
            geometry(roiResidual = 2776.9) to agreeing,
            geometry(roiStats = SANE.copy(areaScale = -0.4)) to agreeing,
            geometry() to flat,
            geometry(roiResidual = 0.0) to agreeing, // S = 0.5 * 1 + 0.5 * 0 = 0.5: between tauLow and tauHigh
        )
        for ((g, d) in cases) {
            val (assessment, checks) = report(g, d)
            val reason = checkNotNull(assessment.insufficientReason) { "case should abstain: $g" }
            assertEquals("reason $reason", expected.getValue(reason), GateReport.firstFailure(checks)?.id)
            // Nothing after the deciding gate is claimed to have passed or failed.
            val idx = checks.indexOfFirst { it.passed == false }
            assertTrue(checks.drop(idx + 1).all { it.passed == null })
        }
    }

    @Test fun passingCaptureHasNoFailure() {
        val (assessment, checks) = report(geometry(roiResidual = 6.0), agreeing)
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, assessment.verdict)
        assertNull(GateReport.firstFailure(checks))
        assertEquals(GateId.entries.size, checks.size)
    }

    @Test fun degenerateHomographyShowsMeasuredAgainstBound() {
        val (assessment, checks) = report(geometry(roiResidual = 2776.9), agreeing)
        assertEquals(InsufficientReason.DEGENERATE_HOMOGRAPHY, assessment.insufficientReason)
        val failed = checkNotNull(GateReport.firstFailure(checks))
        assertEquals(GateId.HOMOGRAPHY_SANITY, failed.id)
        assertTrue(failed.measured, failed.measured.startsWith("residual 2776.9 px; inliers 40/60 (67%)"))
        assertTrue(failed.required, failed.required.startsWith("residual 0–100.0 px; inliers >= 8 and >= 5%; area x0.25–4.00; distortion <= 10.1"))
        assertTrue(failed.required.endsWith("corners <= 200 px outside"))
    }

    @Test fun measuredValuesAreReported() {
        val (_, checks) = report(geometry(translation = 4.0), agreeing)
        val translation = checks.first { it.id == GateId.TRANSLATION }
        assertEquals("4.0 px (0.008 of width)", translation.measured)
        assertEquals(">= 9.6 px (0.020)", translation.required)
        assertTrue(checks.first { it.id == GateId.QUADRANT_COVERAGE }.measured.contains("TL 10 TR 12 BL 15 BR 23"))
    }
}
