package com.vixion.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FusionEngineTest {
    // Depth-path tests use explicit round-number constants so their expected values stay readable; the calibrated
    // defaults are covered by FusionCalibrationTest.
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
        borderStats: HomographyStats? = SANE,
    ) = GeometryEvidence(
        keypoints, quadrants, minPerQuadrant, translation, FRAME_WIDTH, FRAME_HEIGHT, roiResidual, borderResidual, synced, violations,
        roiHomography = roiStats, borderHomography = borderStats,
    )

    private val physical = DoubleArray(30) { it.toDouble() }
    private fun depth(ai: DoubleArray, variance: Double? = null) =
        DepthEvidence(ai, physical, variance ?: DepthEvidence.of(ai, physical).depthVariance)

    private val agreeing = DoubleArray(30) { it / 30.0 }
    private val disagreeing = DoubleArray(30) { if (it % 2 == 0) 0.9 - it * 0.01 else 0.1 + it * 0.01 }

    @Test fun goodCaptureWithAgreeingDepthPasses() {
        val result = engine.decide(geometry(roiResidual = 6.0), depth(agreeing))
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, result.verdict)
        assertEquals(1.0, result.spearmanRho!!, 1e-9)
        assertNull(result.insufficientReason)
    }

    @Test fun flatReplayWithUncorrelatedDepthIsRecaptureSuspected() {
        val result = engine.decide(geometry(roiResidual = 0.2), depth(disagreeing))
        assertEquals(Verdict.RECAPTURE_SUSPECTED, result.verdict)
    }

    @Test fun middleScoreIsInsufficient() {
        val tuned = FusionEngine(config.copy(tauLow = 0.2, tauHigh = 0.9))
        val result = tuned.decide(geometry(roiResidual = 3.0), depth(agreeing))
        assertEquals(Verdict.INSUFFICIENT_EVIDENCE, result.verdict)
        assertEquals(InsufficientReason.SCORE_IN_UNCERTAIN_BAND, result.insufficientReason)
    }

    @Test fun scoreIsWeightedSumOfRhoAndNormalisedResidual() {
        val result = engine.decide(geometry(roiResidual = 3.0), depth(agreeing))
        // rho = 1, residual 3 / saturation 6 = 0.5, weights 0.5/0.5
        assertEquals(0.75, result.score!!, 1e-9)
    }

    @Test fun residualBeyondSaturationIsClamped() {
        // 60 px is far past the 6 px saturation but within the 100 px plausibility bound of a 480x640 frame.
        val result = engine.decide(geometry(roiResidual = 60.0), depth(agreeing))
        assertEquals(1.0, result.score!!, 1e-9)
    }

    @Test fun flatSceneAbstainsBeforeScoring() {
        val flat = DoubleArray(30) { 0.9 + it * 1e-5 }
        val result = engine.decide(geometry(), depth(flat))
        assertEquals(Verdict.INSUFFICIENT_EVIDENCE, result.verdict)
        assertEquals(InsufficientReason.FLAT_SCENE, result.insufficientReason)
        assertNull(result.score)
    }

    @Test fun backgroundLeakageFlagsFlatScreenOnRealDesk() {
        val result = engine.decide(geometry(roiResidual = 0.3, borderResidual = 9.0), depth(agreeing))
        assertEquals(Verdict.RECAPTURE_SUSPECTED, result.verdict)
    }

    @Test fun highBorderResidualAloneDoesNotTriggerLeakage() {
        val result = engine.decide(geometry(roiResidual = 6.0, borderResidual = 9.0), depth(agreeing))
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, result.verdict)
    }

    @Test fun degenerateCorrelationAbstains() {
        val constantPhysical = DepthEvidence(agreeing, DoubleArray(30) { 1.0 }, 0.08)
        val result = engine.decide(geometry(), constantPhysical)
        assertEquals(InsufficientReason.DEGENERATE_CORRELATION, result.insufficientReason)
    }

    @Test fun negativeRhoAddsNothingToTheScore() {
        val reversed = DoubleArray(30) { 1 - it / 30.0 }
        val result = engine.decide(geometry(roiResidual = 3.0), depth(reversed))
        assertEquals(-1.0, result.spearmanRho!!, 1e-9)
        assertEquals(0.25, result.score!!, 1e-9) // 0.5 * clip(-1, 0, 1) + 0.5 * 3 / 6
    }

    @Test fun translationGateIsAFractionOfFrameWidth() {
        val limit = config.minTranslationFrac * FRAME_WIDTH
        assertEquals(InsufficientReason.TOO_LITTLE_TRANSLATION, engine.checkQuality(geometry(translation = limit - 0.01)))
        assertNull(engine.checkQuality(geometry(translation = limit)))
    }

    @Test fun qualityGatesReportTheirReason() {
        assertEquals(InsufficientReason.TOO_FEW_KEYPOINTS, engine.checkQuality(geometry(keypoints = 10)))
        assertEquals(InsufficientReason.POOR_SPATIAL_COVERAGE, engine.checkQuality(geometry(quadrants = 3)))
        assertEquals(InsufficientReason.POOR_SPATIAL_COVERAGE, engine.checkQuality(geometry(minPerQuadrant = 4)))
        assertEquals(InsufficientReason.TOO_LITTLE_TRANSLATION, engine.checkQuality(geometry(translation = 1.0)))
        assertEquals(InsufficientReason.GYRO_NOT_SYNCHRONIZED, engine.checkQuality(geometry(synced = false)))
        assertEquals(InsufficientReason.TOO_MANY_GATE_VIOLATIONS, engine.checkQuality(geometry(violations = 0.9)))
        assertEquals(InsufficientReason.HOMOGRAPHY_FIT_FAILED, engine.checkQuality(geometry(roiResidual = null)))
        assertNull(engine.checkQuality(geometry()))
    }

    @Test fun failedQualityGateShortCircuitsDecide() {
        val result = engine.decide(geometry(keypoints = 5), depth(agreeing))
        assertEquals(Verdict.INSUFFICIENT_EVIDENCE, result.verdict)
        assertEquals(InsufficientReason.TOO_FEW_KEYPOINTS, result.insufficientReason)
    }

    @Test fun depthEvidenceVarianceIsPopulationVariance() {
        val evidence = DepthEvidence.of(doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0))
        assertEquals(0.25, evidence.depthVariance, 1e-12)
        assertNotNull(evidence)
    }

    /** Real sweep from the moto g86 (claim "202"): a diverged fit reported 2776.9 px and used to pass at full weight. */
    @Test fun divergedResidualFromTheDeviceAbstainsAsDegenerateHomography() {
        val g = geometry(keypoints = 113, roiResidual = 2776.9)
        assertEquals(InsufficientReason.DEGENERATE_HOMOGRAPHY, engine.checkQuality(g))
        val result = engine.decide(g, depth(agreeing))
        assertEquals(Verdict.INSUFFICIENT_EVIDENCE, result.verdict)
        assertEquals(InsufficientReason.DEGENERATE_HOMOGRAPHY, result.insufficientReason)
        assertNull(result.score)
    }

    @Test fun residualBoundIsAFractionOfTheFrameDiagonal() {
        val bound = config.maxResidualDiagonalFrac * kotlin.math.hypot(FRAME_WIDTH.toDouble(), FRAME_HEIGHT.toDouble())
        assertEquals(100.0, bound, 1e-9)
        assertNull(engine.checkQuality(geometry(roiResidual = bound)))
        assertEquals(InsufficientReason.DEGENERATE_HOMOGRAPHY, engine.checkQuality(geometry(roiResidual = bound + 0.01)))
    }

    @Test fun nonFiniteResidualIsDegenerate() {
        for (r in listOf(Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(InsufficientReason.DEGENERATE_HOMOGRAPHY, engine.checkQuality(geometry(roiResidual = r)))
        }
    }

    @Test fun eachFitSanityCheckAbstainsOnItsOwn() {
        val bad = listOf(
            SANE.copy(inliers = 7), // below the 8-pair consensus
            SANE.copy(inliers = 8, points = 200), // 4% < 5%
            SANE.copy(areaScale = -0.5), // orientation flip
            SANE.copy(areaScale = 0.2),
            SANE.copy(areaScale = 4.5),
            SANE.copy(areaScale = Double.NaN),
            SANE.copy(maxLocalDistortion = 10.11),
            SANE.copy(maxLocalDistortion = Double.POSITIVE_INFINITY),
            SANE.copy(minCornerW = 0.0), // ROI maps through the line at infinity
            SANE.copy(minCornerW = -0.3),
            SANE.copy(cornerOutsidePx = 200.01),
            SANE.copy(cornerOutsidePx = Double.POSITIVE_INFINITY),
        )
        for (stats in bad) assertEquals("$stats", InsufficientReason.DEGENERATE_HOMOGRAPHY, engine.checkQuality(geometry(roiStats = stats)))
        assertEquals(InsufficientReason.DEGENERATE_HOMOGRAPHY, engine.checkQuality(geometry(roiStats = null)))
        assertNull(engine.checkQuality(geometry(roiStats = SANE.copy(inliers = 8, points = 160, cornerOutsidePx = 200.0, areaScale = 0.25))))
    }

    @Test fun divergedBorderFitCannotTriggerLeakage() {
        // Baseline: a sane 9 px border fit around a planar ROI is the leakage shortcut (no score).
        val leakage = engine.decide(geometry(roiResidual = 0.3, borderResidual = 9.0), depth(agreeing))
        assertEquals(Verdict.RECAPTURE_SUSPECTED, leakage.verdict)
        assertNull(leakage.score)
        // A diverged border fit (implausible residual, or a flipped map) is no evidence of a 3-D background: scored normally.
        val diverged = engine.decide(geometry(roiResidual = 0.3, borderResidual = 900.0), depth(agreeing))
        assertNotNull(diverged.score)
        val flipped = engine.decide(geometry(roiResidual = 0.3, borderResidual = 9.0, borderStats = SANE.copy(areaScale = -1.0)), depth(agreeing))
        assertNotNull(flipped.score)
    }

    @Test(expected = IllegalArgumentException::class)
    fun weightsMustSumToOne() { FusionConfig(wDepth = 0.7, wGeometry = 0.7) }

    @Test(expected = IllegalArgumentException::class)
    fun thresholdsMustBeOrdered() { FusionConfig(tauLow = 0.8, tauHigh = 0.2) }

    private companion object {
        const val FRAME_WIDTH = 480
        const val FRAME_HEIGHT = 640
        val SANE = HomographyStats(inliers = 40, points = 60, areaScale = 1.02, minCornerW = 0.97, cornerOutsidePx = 0.0, maxLocalDistortion = 2.0)
    }
}
