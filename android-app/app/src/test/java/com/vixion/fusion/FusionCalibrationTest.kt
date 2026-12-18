package com.vixion.fusion

import com.vixion.Contracts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** contracts/calibration_v1.json is the single source of the calibrated constants; feasibility-spike asserts the same file. */
class FusionCalibrationTest {
    private val contract = Json.parseToJsonElement(Contracts.read("calibration_v1.json")).jsonObject
    private val presets = contract.getValue("presets").jsonObject

    private fun d(o: JsonObject, k: String) = o.getValue(k).jsonPrimitive.double

    @Test fun androidDefaultsEqualTheGeometryOnlyPreset() {
        assertEquals("geometry_only", contract.getValue("default_preset").jsonPrimitive.content)
        val p = presets.getValue("geometry_only").jsonObject
        val c = FusionConfig()
        assertFalse(c.useDepth)
        assertEquals(p.getValue("use_depth").jsonPrimitive.boolean, c.useDepth)
        assertEquals(d(p, "w1"), c.wDepth, 0.0)
        assertEquals(1 - d(p, "w1"), c.wGeometry, 0.0)
        assertEquals(d(p, "r_sat"), c.residualSaturationPx, 0.0)
        assertEquals(d(p, "tau_low"), c.tauLow, 0.0)
        assertEquals(d(p, "tau_high"), c.tauHigh, 0.0)
        assertEquals(d(p, "min_relief_ratio"), c.minReliefRatio, 0.0)
        assertNull(c.depthVetoRho)
    }

    @Test fun depthVetoPresetEqualsTheContractAndKeepsTheGeometryScore() {
        val p = presets.getValue("geometry_depth_veto").jsonObject
        val c = FusionConfig.WITH_DEPTH_VETO
        assertEquals(p.getValue("use_depth").jsonPrimitive.boolean, c.useDepth)
        assertEquals(d(p, "w1"), c.wDepth, 0.0)
        assertEquals(d(p, "r_sat"), c.residualSaturationPx, 0.0)
        assertEquals(d(p, "tau_low"), c.tauLow, 0.0)
        assertEquals(d(p, "tau_high"), c.tauHigh, 0.0)
        assertEquals(d(p, "min_relief_ratio"), c.minReliefRatio, 0.0)
        assertEquals(d(p, "rho_veto"), c.depthVetoRho!!, 0.0)
        val geometryOnly = presets.getValue("geometry_only").jsonObject
        assertEquals(d(geometryOnly, "tau_low"), d(p, "tau_low"), 0.0) // the veto preset reuses the geometry operating point
    }

    @Test fun depthPresetEqualsTheGeometryDepthPreset() {
        val p = presets.getValue("geometry_depth").jsonObject
        val c = FusionConfig.WITH_DEPTH
        assertTrue(c.useDepth)
        assertEquals(d(p, "w1"), c.wDepth, 1e-12)
        assertEquals(1 - d(p, "w1"), c.wGeometry, 1e-12)
        assertEquals(d(p, "r_sat"), c.residualSaturationPx, 0.0)
        assertEquals(d(p, "tau_low"), c.tauLow, 0.0)
        assertEquals(d(p, "tau_high"), c.tauHigh, 0.0)
    }

    @Test fun provenanceIsPreliminary() {
        assertTrue(contract.getValue("status").jsonPrimitive.content.startsWith("PRELIMINARY"))
        assertEquals(8, contract.getValue("calibration_clip_count").jsonPrimitive.double.toInt())
        assertEquals(listOf("laptop_ips"), contract.getValue("screens").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun geometryOnlyEngineNeedsNoDepthAndDoesNotRunDepthChecks() {
        val engine = FusionEngine(FusionConfig())
        val sane = HomographyStats(40, 60, 1.02, 0.97, 0.0, 2.0)
        fun geo(r: Double) = GeometryEvidence(60, 4, 10, 60.0, 480, 640, r, null, true, 0.0, roiHomography = sane, borderHomography = sane)
        // No depth is supplied: a flat depth map cannot cause a FLAT_SCENE abstention and no rho is reported.
        val low = engine.decide(geo(0.3), null)
        assertEquals(Verdict.RECAPTURE_SUSPECTED, low.verdict)
        assertEquals(0.3 / 4.0, low.score!!, 1e-12)
        assertNull(low.spearmanRho)
        assertEquals(Verdict.CAPTURE_CHECKS_PASSED, engine.decide(geo(4.0), null).verdict)
        val mid = engine.decide(geo(2.2), null) // S = 0.55, inside [0.484, 0.627]
        assertEquals(Verdict.INSUFFICIENT_EVIDENCE, mid.verdict)
        assertEquals(InsufficientReason.SCORE_IN_UNCERTAIN_BAND, mid.insufficientReason)
        assertNotNull(mid.score)
    }

    @Test fun geometryOnlyGateReportMarksDepthChecksNotComputed() {
        val config = FusionConfig()
        val engine = FusionEngine(config)
        val g = GeometryEvidence(60, 4, 10, 20.0, 480, 640, 4.0, null, true, 0.0, roiHomography = HomographyStats(40, 60, 1.02, 0.97, 0.0, 2.0))
        val assessment = engine.decide(g, null)
        val checks = GateReport.build(config, g, null, assessment)
        assertNull(GateReport.firstFailure(checks))
        val byId = checks.associateBy { it.id }
        assertNull(byId.getValue(GateId.DEPTH_VARIANCE).passed)
        assertTrue(byId.getValue(GateId.DEPTH_VARIANCE).measured.startsWith("not computed"))
        assertTrue(byId.getValue(GateId.DEPTH_CORRELATION).measured.startsWith("not computed"))
        assertEquals(true, byId.getValue(GateId.FUSED_SCORE).passed)
    }

    @Test(expected = IllegalArgumentException::class)
    fun depthWeightWithoutDepthIsRejected() { FusionConfig(wDepth = 0.5, wGeometry = 0.5) }

    @Test(expected = IllegalArgumentException::class)
    fun depthEvidenceIsRequiredWhenDepthIsOn() {
        FusionEngine(FusionConfig.WITH_DEPTH).decide(GeometryEvidence(60, 4, 10, 20.0, 480, 640, 4.0, null, true, 0.0, roiHomography = HomographyStats(40, 60, 1.02, 0.97, 0.0, 2.0)), null)
    }
}
