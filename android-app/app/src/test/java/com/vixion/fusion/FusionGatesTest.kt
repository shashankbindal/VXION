package com.vixion.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The three geometry-side additions to the verdict: the leakage gate, the low-relief gate and the depth veto. */
class FusionGatesTest {
    private val sane = HomographyStats(inliers = 40, points = 60, areaScale = 1.02, minCornerW = 0.97, cornerOutsidePx = 0.0, maxLocalDistortion = 2.0)

    private fun geometry(roi: Double, translation: Double = 80.0, border: Double? = null, borderStats: HomographyStats? = sane) =
        GeometryEvidence(60, 4, 10, translation, 480, 640, roi, border, true, 0.0, roiHomography = sane, borderHomography = borderStats)

    private val physical = DoubleArray(30) { it.toDouble() }
    private val agreeing = DepthEvidence.of(DoubleArray(30) { it / 30.0 }, physical)
    private val reversed = DepthEvidence.of(DoubleArray(30) { 1 - it / 30.0 }, physical)

    private val geometryOnly = FusionEngine(FusionConfig())
    private val veto = FusionEngine(FusionConfig.WITH_DEPTH_VETO)

    // --- background leakage: a geometry gate, independent of the depth model ---

    @Test fun planarItemOnA3dBackgroundIsSuspectedWithoutDepth() {
        val result = geometryOnly.decide(geometry(roi = 0.3, border = 9.0), null)
        assertEquals(Verdict.RECAPTURE_SUSPECTED, result.verdict)
        assertTrue(result.backgroundLeakage)
        assertNull(result.score)
    }

    @Test fun leakageNeedsAPlanarRoiAndAMeasuredSaneBorder() {
        assertFalse(geometryOnly.leakage(geometry(roi = 1.01, border = 9.0)))
        assertFalse(geometryOnly.leakage(geometry(roi = 0.3, border = 3.99)))
        assertFalse(geometryOnly.leakage(geometry(roi = 0.3, border = null)))
        assertFalse(geometryOnly.leakage(geometry(roi = 0.3, border = 9.0, borderStats = sane.copy(areaScale = -1.0))))
        assertFalse(geometryOnly.leakage(geometry(roi = 0.3, border = 900.0))) // diverged border fit
        assertTrue(geometryOnly.leakage(geometry(roi = 1.0, border = 4.0)))
    }

    @Test fun leakageIsDecidedBeforeTheDepthChecks() {
        val flat = DepthEvidence(DoubleArray(30) { 0.9 + it * 1e-5 }, physical, 0.0)
        val fused = FusionEngine(FusionConfig.WITH_DEPTH)
        assertEquals(Verdict.RECAPTURE_SUSPECTED, fused.decide(geometry(roi = 0.3, border = 9.0), flat).verdict)
        assertEquals(InsufficientReason.FLAT_SCENE, fused.decide(geometry(roi = 0.3), flat).insufficientReason)
    }

    // --- low relief: a suspicion needs a sweep long enough to rule out a low-relief real item ---

    @Test fun suspicionNeedsTheTranslationAThinRealItemWouldHaveShown() {
        val config = FusionConfig()
        val needed = checkNotNull(config.minTranslationForSuspicionPx)
        assertEquals(config.tauLow * config.residualSaturationPx / config.minReliefRatio, needed, 1e-9)
        assertEquals(40.3, needed, 0.05)
        assertEquals(Verdict.RECAPTURE_SUSPECTED, geometryOnly.decide(geometry(roi = 0.5, translation = needed), null).verdict)
        val short = geometryOnly.decide(geometry(roi = 0.5, translation = needed - 0.1), null)
        assertEquals(Verdict.INSUFFICIENT_EVIDENCE, short.verdict)
        assertEquals(InsufficientReason.LOW_RELIEF_EVIDENCE, short.insufficientReason)
        assertNotNull(short.score)
    }

    @Test fun shortSweepNeverDowngradesAPassOrTheUncertainBand() {
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, geometryOnly.decide(geometry(roi = 4.0, translation = 12.0), null).verdict)
        assertEquals(InsufficientReason.SCORE_IN_UNCERTAIN_BAND, geometryOnly.decide(geometry(roi = 2.2, translation = 12.0), null).insufficientReason)
    }

    @Test fun reliefGateCanBeSwitchedOffAndDoesNotApplyToTheFusedScore() {
        val off = FusionEngine(FusionConfig(minReliefRatio = 0.0))
        assertNull(off.config.minTranslationForSuspicionPx)
        assertEquals(Verdict.RECAPTURE_SUSPECTED, off.decide(geometry(roi = 0.5, translation = 12.0), null).verdict)
        assertNull(FusionConfig.WITH_DEPTH.minTranslationForSuspicionPx)
    }

    // --- depth veto: depth may only downgrade a geometry pass ---

    @Test fun agreeingDepthKeepsTheGeometryPass() {
        val result = veto.decide(geometry(roi = 4.0), agreeing)
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, result.verdict)
        assertEquals(1.0, result.spearmanRho!!, 1e-9)
    }

    @Test fun contradictingDepthDowngradesAPassToInsufficientEvidence() {
        val result = veto.decide(geometry(roi = 4.0), reversed)
        assertEquals(Verdict.INSUFFICIENT_EVIDENCE, result.verdict)
        assertEquals(InsufficientReason.DEPTH_CONTRADICTS_GEOMETRY, result.insufficientReason)
        assertEquals(-1.0, result.spearmanRho!!, 1e-9)
        assertNotNull(result.score)
    }

    @Test fun uninformativeDepthNeverVetoes() {
        val limit = checkNotNull(FusionConfig.WITH_DEPTH_VETO.depthVetoRho)
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, veto.decide(geometry(roi = 4.0), DepthEvidence(reversed.aiDepth, physical, 0.0)).verdict) // flat map
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, veto.decide(geometry(roi = 4.0), DepthEvidence(agreeing.aiDepth, DoubleArray(30) { 1.0 }, 0.08)).verdict) // rho undefined
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, veto.decide(geometry(roi = 4.0), null).verdict) // model not run
        assertFalse(veto.depthVetoes(reversed, limit)) // the limit itself is not below the limit
        assertTrue(veto.depthVetoes(reversed, limit - 0.01))
    }

    @Test fun depthNeverCreatesAPassOrRemovesASuspicion() {
        assertEquals(Verdict.RECAPTURE_SUSPECTED, veto.decide(geometry(roi = 0.5), agreeing).verdict)
        assertEquals(InsufficientReason.SCORE_IN_UNCERTAIN_BAND, veto.decide(geometry(roi = 2.2), agreeing).insufficientReason)
    }

    @Test fun depthIsIgnoredWhenTheModelIsOff() {
        val result = geometryOnly.decide(geometry(roi = 4.0), reversed)
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, result.verdict)
        assertNull(result.spearmanRho)
    }

    @Test fun vetoConfigurationRules() {
        assertTrue(FusionConfig.WITH_DEPTH_VETO.useDepth)
        assertFalse(FusionConfig.WITH_DEPTH_VETO.fusesDepth)
        assertEquals(0.0, FusionConfig.WITH_DEPTH_VETO.wDepth, 0.0)
        assertTrue(FusionConfig.WITH_DEPTH.fusesDepth)
    }

    @Test(expected = IllegalArgumentException::class)
    fun vetoWithoutDepthIsRejected() { FusionConfig(depthVetoRho = 0.2) }

    @Test(expected = IllegalArgumentException::class)
    fun vetoWithADepthWeightIsRejected() { FusionConfig(useDepth = true, wDepth = 0.5, wGeometry = 0.5, depthVetoRho = 0.2) }

    // --- the gate report names the gate that decided ---

    private fun firstFailure(engine: FusionEngine, g: GeometryEvidence, depth: DepthEvidence?): GateCheck? {
        val assessment = engine.decide(g, depth)
        val checks = GateReport.build(engine.config, g, depth, assessment)
        assertEquals(GateId.entries.size, checks.size)
        return GateReport.firstFailure(checks)
    }

    @Test fun reportNamesLeakageReliefAndVeto() {
        val leak = firstFailure(geometryOnly, geometry(roi = 0.3, border = 9.0), null)!!
        assertEquals(GateId.BACKGROUND_LEAKAGE, leak.id)
        assertEquals("border 9.00 px, ROI 0.30 px", leak.measured)

        val relief = firstFailure(geometryOnly, geometry(roi = 0.5, translation = 20.0), null)!!
        assertEquals(GateId.RELIEF_EVIDENCE, relief.id)
        assertEquals("20.0 px lateral translation", relief.measured)
        assertTrue(relief.required, relief.required.startsWith(">= 40.3 px"))

        val vetoed = firstFailure(veto, geometry(roi = 4.0), reversed)!!
        assertEquals(GateId.DEPTH_VETO, vetoed.id)
        assertEquals("rho -1.000", vetoed.measured)

        assertNull(firstFailure(veto, geometry(roi = 4.0), agreeing))
        assertNull(firstFailure(geometryOnly, geometry(roi = 4.0), null))
    }

    @Test fun reportExplainsWhyAVetoDidNotRun() {
        val g = geometry(roi = 0.5)
        val checks = GateReport.build(veto.config, g, null, veto.decide(g, null)).associateBy { it.id }
        assertEquals("not run (geometry did not pass)", checks.getValue(GateId.DEPTH_VETO).measured)
        assertNull(checks.getValue(GateId.DEPTH_VETO).passed)
    }
}
