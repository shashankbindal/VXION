package com.vixion.geometry

import com.vixion.Contracts
import com.vixion.depth.DepthMap
import com.vixion.depth.DepthPreprocessor
import com.vixion.fusion.DepthEvidence
import com.vixion.fusion.FusionConfig
import com.vixion.fusion.FusionEngine
import com.vixion.fusion.GeometryEvidence
import com.vixion.fusion.HomographyStats
import com.vixion.fusion.InsufficientReason
import com.vixion.fusion.Spearman
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.hypot

/**
 * contracts/geometry_vectors.json holds a SYNTHETIC sweep tracked by feasibility-spike (OpenCV corner detection, LK
 * and RANSAC fits are inputs, since they cannot run in a JVM test). The pure-Kotlin half of the pipeline must turn
 * those inputs into the same residuals, depth samples, correlation, score and verdict as the Python code.
 */
class GeometryVectorsTest {
    private val v = Json.parseToJsonElement(Contracts.read("geometry_vectors.json")).jsonObject

    private fun doubles(e: JsonElement?) = e!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
    private fun points(key: String) = v.getValue(key).jsonArray.flatMap { p -> p.jsonArray.map { it.jsonPrimitive.double } }.toDoubleArray()
    private fun num(key: String, obj: JsonObject = v) = obj.getValue(key).jsonPrimitive.double
    private fun assertArray(expected: DoubleArray, actual: DoubleArray, eps: Double) {
        assertEquals(expected.size, actual.size)
        expected.indices.forEach { assertEquals("element $it", expected[it], actual[it], eps) }
    }

    private val width = v.getValue("frame_px").jsonArray[0].jsonPrimitive.int
    private val height = v.getValue("frame_px").jsonArray[1].jsonPrimitive.int
    private val optics = v.getValue("optics").jsonObject
    private val intrinsics = CameraIntrinsics.fromPhysical(num("focal_length_mm", optics), num("sensor_long_side_mm", optics), width, height)
    private val inRoi = v.getValue("in_roi").jsonArray.map { it.jsonPrimitive.boolean }
    private val p0 = points("p0")
    private val pN = points("pN")

    private fun bodyRotation(): Mat3 {
        val gyro = v.getValue("gyro_camera_frame").jsonObject
        val times = gyro.getValue("timestamps_ns").jsonArray.map { it.jsonPrimitive.long }
        val omega = gyro.getValue("omega").jsonArray.map { doubles(it) }
        val samples = times.indices.map { GyroSample(times[it], omega[it][0], omega[it][1], omega[it][2]) }
        val window = v.getValue("window_ns").jsonArray.map { it.jsonPrimitive.long }
        return GyroMath.integrate(samples, window[0], window[1])
    }

    private fun rotationMap() = GyroMath.rotationHomography(intrinsics, bodyRotation())

    private fun derotated(): DoubleArray {
        val h = rotationMap()
        return DoubleArray(p0.size).also { out ->
            for (i in 0 until p0.size / 2) GyroMath.project(h, p0[2 * i], p0[2 * i + 1])!!.let { (x, y) -> out[2 * i] = x; out[2 * i + 1] = y }
        }
    }

    private fun select(points: DoubleArray, roi: Boolean) =
        inRoi.indices.filter { inRoi[it] == roi }.flatMap { listOf(points[2 * it], points[2 * it + 1]) }.toDoubleArray()

    private fun parallax(derot: DoubleArray) = inRoi.indices.filter { inRoi[it] }
        .map { hypot(pN[2 * it] - derot[2 * it], pN[2 * it + 1] - derot[2 * it + 1]) }.toDoubleArray()

    @Test fun intrinsicsAndGyroIntegrationMatch() {
        assertArray(doubles(v["K"]), intrinsics.matrix(), 1e-9)
        // Python returns R_0N, the transpose of the body rotation; the window overhangs the samples at both ends.
        assertArray(doubles(v["R_0N"]), GyroMath.transpose(bodyRotation()), 1e-12)
    }

    @Test fun derotationParallaxAndResidualsMatch() {
        val derot = derotated()
        assertArray(points("derotated"), derot, 1e-6)
        assertEquals(num("trans_px"), Residuals.median(parallax(derot)), 1e-6)
        assertEquals(num("trans_px") / width, num("trans_frac"), 1e-12)
        assertEquals(num("r_roi"), Residuals.symmetricTransfer(doubles(v["h_roi"]), select(derot, true), select(pN, true))!!, 1e-6)
        val hBorder = v["h_border"]
        if (hBorder != null && hBorder != JsonNull) {
            assertEquals(num("r_border"), Residuals.symmetricTransfer(doubles(hBorder), select(derot, false), select(pN, false))!!, 1e-6)
        }
    }

    private fun assertStats(expected: JsonObject, actual: HomographyStats) {
        assertEquals(expected.getValue("inliers").jsonPrimitive.int, actual.inliers)
        assertEquals(expected.getValue("points").jsonPrimitive.int, actual.points)
        assertEquals(num("area_scale", expected), actual.areaScale, 1e-9)
        assertEquals(num("min_corner_w", expected), actual.minCornerW, 1e-9)
        assertEquals(num("corner_outside_px", expected), actual.cornerOutsidePx, 1e-6)
        assertEquals(num("max_local_distortion", expected), actual.maxLocalDistortion, 1e-8)
    }

    private val roiRegion: DoubleArray get() = v.getValue("roi_px").jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()

    @Test fun homographySanityStatsAndVerdictMatch() {
        val derot = derotated()
        val ransac = GeometryConfig().ransacReprojThresholdPx
        val engine = FusionEngine(FusionConfig())
        val stats = Residuals.homographyStats(doubles(v["h_roi"]), select(derot, true), select(pN, true), ransac, roiRegion, width, height, rotationMap())
        assertStats(v.getValue("h_roi_stats").jsonObject, stats)
        assertEquals(v.getValue("h_roi_sane").jsonPrimitive.boolean, engine.homographySane(num("r_roi"), stats, width, height))

        val deg = v.getValue("degenerate_homography").jsonObject
        val h = doubles(deg["h"])
        val r = Residuals.symmetricTransfer(h, select(derot, true), select(pN, true))!!
        assertEquals(num("r_roi", deg), r, 1e-6)
        val degStats = Residuals.homographyStats(h, select(derot, true), select(pN, true), ransac, roiRegion, width, height, rotationMap())
        assertStats(deg.getValue("stats").jsonObject, degStats)
        assertEquals(deg.getValue("sane").jsonPrimitive.boolean, engine.homographySane(r, degStats, width, height))
        assertEquals("degenerate_homography", deg.getValue("gate_reason").jsonPrimitive.content)
        val evidence = GeometryEvidence(
            roiKeypoints = v.getValue("n_roi").jsonPrimitive.int, quadrantsCovered = 4,
            minPointsInCoveredQuadrant = v.getValue("quadrant_min").jsonPrimitive.int, lateralTranslationPx = num("trans_px"),
            frameWidthPx = width, frameHeightPx = height, roiResidualPx = r, borderResidualPx = null, gyroSynchronized = true,
            gateViolationFraction = 0.0, roiHomography = degStats,
        )
        assertEquals(InsufficientReason.DEGENERATE_HOMOGRAPHY, engine.checkQuality(evidence))
        val phone = v.getValue("phone_residual_regression").jsonObject
        val bad = evidence.copy(roiResidualPx = num("r_roi", phone), roiHomography = stats)
        val reason = checkNotNull(engine.checkQuality(bad))
        assertEquals(phone.getValue("gate_reason").jsonPrimitive.content, reason.name.lowercase())
        assertEquals(phone.getValue("verdict").jsonPrimitive.content, engine.abstain(reason).verdict.wireName)
    }

    @Test fun roiMembershipAndCoverageMatch() {
        val roi = Roi.centered(width, height, GeometryConfig().roiFraction)
        assertEquals(v.getValue("roi_px").jsonArray.map { it.jsonPrimitive.int }, listOf(roi.left, roi.top, roi.right, roi.bottom))
        val counts = IntArray(4)
        for (i in inRoi.indices) {
            assertEquals("track $i", inRoi[i], roi.contains(p0[2 * i], p0[2 * i + 1]))
            if (inRoi[i]) counts[roi.quadrant(p0[2 * i], p0[2 * i + 1])]++
        }
        assertEquals(v.getValue("n_roi").jsonPrimitive.int, counts.sum())
        assertEquals(v.getValue("quadrant_min").jsonPrimitive.int, counts.min())
    }

    @Test fun depthCorrelationScoreAndVerdictMatch() {
        val depth = v.getValue("depth").jsonObject
        val (mapW, mapH) = depth.getValue("raw_size").jsonArray.map { it.jsonPrimitive.int }
        val normalized = DepthPreprocessor.normalise(doubles(depth["raw"]).map(Double::toFloat).toFloatArray())
        assertArray(doubles(depth["normalized"]), normalized.map(Float::toDouble).toDoubleArray(), 1e-5)
        val map = DepthMap(normalized, mapW, mapH, "TEST", 0)
        val roiStart = select(p0, true)
        val ai = DoubleArray(roiStart.size / 2) { map.sample(roiStart[2 * it], roiStart[2 * it + 1], width, height) }
        assertArray(doubles(depth["sampled"]), ai, 1e-5)
        val evidence = DepthEvidence.of(ai, parallax(derotated()))
        assertEquals(num("variance", depth), evidence.depthVariance, 1e-5)
        assertEquals(num("rho", depth), Spearman.rho(evidence.aiDepth, evidence.physicalDepth)!!, 1e-9)

        val f = v.getValue("fusion").jsonObject
        val engine = FusionEngine(FusionConfig(useDepth = true, wDepth = num("w1", f), wGeometry = 1 - num("w1", f), residualSaturationPx = num("r_sat", f), tauHigh = num("tau_high", f), tauLow = num("tau_low", f)))
        val geometry = GeometryEvidence(
            roiKeypoints = v.getValue("n_roi").jsonPrimitive.int,
            quadrantsCovered = 4,
            minPointsInCoveredQuadrant = v.getValue("quadrant_min").jsonPrimitive.int,
            lateralTranslationPx = num("trans_px"),
            frameWidthPx = width,
            frameHeightPx = height,
            roiResidualPx = num("r_roi"),
            borderResidualPx = v["r_border"]?.takeIf { it != JsonNull }?.jsonPrimitive?.double,
            gyroSynchronized = true,
            gateViolationFraction = 0.0,
            roiHomography = Residuals.homographyStats(
                doubles(v["h_roi"]), select(derotated(), true), select(pN, true), GeometryConfig().ransacReprojThresholdPx, roiRegion, width, height, rotationMap(),
            ),
        )
        assertEquals("ok", v.getValue("gate_reason").jsonPrimitive.content)
        assertNull(engine.checkQuality(geometry))
        val assessment = engine.decide(geometry, evidence)
        assertEquals(num("score", f), assessment.score!!, 1e-6)
        assertEquals(f.getValue("verdict").jsonPrimitive.content, assessment.verdict.wireName)
    }

    @Test fun constantInputIsDegenerateOnBothSides() {
        val d = v.getValue("degenerate_spearman").jsonObject
        assertEquals(JsonNull, d["rho"])
        assertNull(Spearman.rho(doubles(d["ai"]), doubles(d["phys"])))
    }
}
