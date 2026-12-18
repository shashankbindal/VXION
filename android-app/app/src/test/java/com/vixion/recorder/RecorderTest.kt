package com.vixion.recorder

import com.vixion.geometry.AnalysisFrame
import com.vixion.geometry.CameraIntrinsics
import com.vixion.recorder.TimestampAlignment.AlignmentMethod
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.StringWriter

class GyroCsvTest {
    private fun sample(ns: Long, x: Float = 0.1f) = RawGyroSample(ns, x, -0.2f, 0.3f)

    @Test fun headerIsExactlyWhatPythonExpects() {
        val out = StringWriter().also { GyroCsv.write(it, emptyList(), 0) }
        assertEquals("timestamp,wx,wy,wz\n", out.toString())
    }

    @Test fun timestampsAreSecondsFromOriginAndSamplesBeforeItAreDropped() {
        val out = StringWriter()
        val rows = GyroCsv.write(out, listOf(sample(900_000_000), sample(1_000_000_000), sample(1_500_000_000), sample(2_000_000_000)), originNs = 1_000_000_000)
        assertEquals(3, rows)
        val lines = out.toString().lines().filter { it.isNotBlank() }
        assertEquals(4, lines.size)
        assertEquals(0.0, lines[1].split(',')[0].toDouble(), 0.0)
        assertEquals(0.5, lines[2].split(',')[0].toDouble(), 1e-12)
        assertEquals(1.0, lines[3].split(',')[0].toDouble(), 1e-12)
    }

    @Test fun duplicateTimestampsAreDroppedSoTimeIsStrictlyIncreasing() {
        val out = StringWriter()
        assertEquals(2, GyroCsv.write(out, listOf(sample(10), sample(10), sample(20)), originNs = 0))
    }

    @Test fun valuesRoundTripWithoutLocaleDecimalCommas() {
        val row = GyroCsv.row(1.25, 0.5f, -0.25f, 3.0e-5f).split(',')
        assertEquals(4, row.size)
        assertEquals(1.25, row[0].toDouble(), 0.0)
        assertEquals(0.5, row[1].toDouble(), 1e-9)
        assertEquals(-0.25, row[2].toDouble(), 1e-9)
        assertEquals(3.0e-5, row[3].toDouble(), 1e-12)
    }
}

class TimestampAlignmentTest {
    private val period = 33_333_333L

    @Test fun realtimeSourceSnapsToFirstFrameAtOrAfterStartMinusOnePeriod() {
        val start = 5_000_000_000L
        val frames = listOf(start - 2 * period, start - period + 1, start + 10, start + period)
        val a = TimestampAlignment.originNs(start, frames, timestampsRealtime = true, framePeriodNs = period)
        assertEquals(start - period + 1, a.originNs)
        assertEquals(AlignmentMethod.FIRST_FRAME_SENSOR_TIMESTAMP, a.method)
    }

    @Test fun unknownSourceFallsBackToStartEvent() {
        val a = TimestampAlignment.originNs(7L, listOf(1L, 8L), timestampsRealtime = false, framePeriodNs = period)
        assertEquals(7L, a.originNs)
        assertEquals(AlignmentMethod.START_EVENT, a.method)
    }

    @Test fun noFramesFallsBackToStartEvent() =
        assertEquals(AlignmentMethod.START_EVENT, TimestampAlignment.originNs(7L, emptyList(), true, period).method)

    @Test fun secondsSinceIsSignedAndInSeconds() {
        assertEquals(1.5, TimestampAlignment.secondsSince(1_000_000_000, 2_500_000_000), 0.0)
        assertEquals(-0.1, TimestampAlignment.secondsSince(1_000_000_000, 900_000_000), 1e-12)
    }
}

class ClipStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val real = ClipRequest.Dataset(ClipLabel.REAL, "mug print", "moto g86", ClipSplit.CALIBRATION)
    private val replay = ClipRequest.Dataset(ClipLabel.REPLAY, "mug,on screen", "laptop oled", ClipSplit.TEST)

    @Test fun idsAutoIncrementPerLabelAndSurviveDeletionGaps() {
        val store = ClipStore(folder.newFolder("clips"))
        assertEquals("real_01", store.nextId(real))
        store.videoFile("real_01").writeText("x")
        store.videoFile("real_02").writeText("x")
        assertEquals("real_03", store.nextId(real))
        assertEquals("replay_01", store.nextId(replay))
        store.videoFile("real_01").delete()
        assertEquals("real_03", store.nextId(real))
    }

    @Test fun datasetRowsMatchTheExtractorHeaderAndSanitiseCommas() {
        val store = ClipStore(folder.newFolder("clips"))
        store.append("real_01", real, hasGyro = true)
        store.append("replay_01", replay, hasGyro = false)
        val lines = store.directory.resolve("manifest.csv").readLines()
        assertEquals("clip_id,video,gyro,label,device,scene,split", lines[0])
        assertEquals("real_01,real_01.mp4,real_01.csv,real,moto g86,mug print,calibration", lines[1])
        assertEquals("replay_01,replay_01.mp4,,replay,laptop oled,mug_on screen,test", lines[2])
        assertEquals(7, lines[2].split(',').size)
    }

    @Test fun sanityClipsNeverTouchTheMetricsManifest() {
        val store = ClipStore(folder.newFolder("clips"))
        val sanity = ClipRequest.Sanity(SanityKind.ROTATION_ONLY, "moto g86")
        assertEquals("sanity_rotation_01", store.nextId(sanity))
        store.append("sanity_rotation_01", sanity, hasGyro = true)
        assertFalse(store.directory.resolve("manifest.csv").exists())
        assertTrue(store.directory.resolve("sanity_manifest.csv").readText().contains("sanity_rotation_01,sanity_rotation_01.mp4,sanity_rotation_01.csv,rotation,moto g86"))
        assertTrue(store.list().single().isSanity)
    }

    @Test fun deleteRemovesFilesAndOnlyThatRow() {
        val store = ClipStore(folder.newFolder("clips"))
        listOf("real_01", "real_02").forEach {
            store.videoFile(it).writeText("v"); store.gyroFile(it).writeText("g"); store.append(it, real, true)
        }
        store.delete("real_01")
        assertFalse(store.videoFile("real_01").exists())
        assertFalse(store.gyroFile("real_01").exists())
        assertEquals(listOf("real_02"), store.list().map { it.clipId })
        assertEquals(2, store.directory.resolve("manifest.csv").readLines().size)
    }
}

class CameraDiagnosticsTest {
    @Test fun offModesAreHonoured() {
        val status = StabilizationReport.evaluate(StabilizationObservation(setOf(0), setOf(0)))
        assertEquals(true, status.honoured)
        assertNull(status.warning)
    }

    @Test fun anyVideoStabilizationOnIsFlagged() {
        val status = StabilizationReport.evaluate(StabilizationObservation(setOf(0, 1), setOf(0)))
        assertEquals(false, status.honoured)
        assertEquals(StabilizationWarning.VIDEO_STABILIZATION_ON, status.warning)
    }

    @Test fun opticalStabilizationOnIsFlagged() =
        assertEquals(StabilizationWarning.OPTICAL_STABILIZATION_ON, StabilizationReport.evaluate(StabilizationObservation(setOf(0), setOf(1))).warning)

    @Test fun nothingObservedIsNotClaimedAsOff() {
        val status = StabilizationReport.evaluate(StabilizationObservation(emptySet(), emptySet()))
        assertNull(status.honoured)
        assertEquals(StabilizationWarning.NOT_YET_OBSERVED, status.warning)
    }

    @Test fun mainCameraHeuristic() {
        val main = MainCameraCheck.equivalentFocalMm(5.0, 6.4, 4.8) // 5 mm on a 1/2.5"-class sensor
        assertEquals(27.0, main, 0.5)
        assertNull(MainCameraCheck.warning(1f, main))
        assertNotNull(MainCameraCheck.warning(2f, main))
        assertNotNull(MainCameraCheck.warning(1f, MainCameraCheck.equivalentFocalMm(2.0, 6.4, 4.8))) // ultra-wide
    }

    @Test fun portraitFieldOfViewUsesCroppedShortSide() {
        // 16:9 video on the long sensor side 6.4 mm: width = 6.4 * 1080 / 1920 = 3.6 mm, f = 5 mm
        val hfov = FieldOfView.portraitHorizontalDeg(5.0, 6.4, 1920, 1080)!!
        assertEquals(2 * Math.toDegrees(Math.atan(3.6 / 10.0)), hfov, 1e-9)
        assertNull(FieldOfView.portraitHorizontalDeg(0.0, 6.4, 1920, 1080))
    }

    @Test fun fourByThreeVideoFieldOfViewEqualsTheAnalysisFrameIntrinsics() {
        // 1440x1080 spans the whole sensor, as the 480x640 ImageAnalysis frame does: same FOV as the tracker's K.
        val k = CameraIntrinsics.fromPhysical(5.0, 6.4, AnalysisFrame.WIDTH_PX, AnalysisFrame.HEIGHT_PX)
        val analysisHfov = 2 * Math.toDegrees(Math.atan(AnalysisFrame.WIDTH_PX / (2 * k.fx)))
        assertEquals(analysisHfov, FieldOfView.portraitHorizontalDeg(5.0, 6.4, 1440, 1080)!!, 1e-9)
    }

    @Test fun videoAspectCheckAcceptsOnlyFourByThree() {
        assertNull(VideoAspectCheck.warning(1440, 1080))
        assertNull(VideoAspectCheck.warning(0, 0)) // size not known yet
        assertNotNull(VideoAspectCheck.warning(1920, 1080))
        assertTrue(AnalysisFrame.hasAnalysisAspect(480, 640) && AnalysisFrame.hasAnalysisAspect(800, 600))
        assertFalse(AnalysisFrame.hasAnalysisAspect(720, 480))
    }
}

class CameraInfoFileTest {
    private val optics = CameraOptics("0", 5.0, 6.4, 4.8, listOf(3000.0, 3000.0, 2000.0, 1500.0, 0.0), 4000, 3000, "REALTIME", 1f, 1920, 1080)
    private fun clip(honoured: Boolean) = CameraInfoFile.clip(
        ClipObservation(StabilizationReport.evaluate(StabilizationObservation(setOf(if (honoured) 0 else 1), setOf(0))), "START_EVENT", 0.1, 400),
    )

    @Test fun cameraBlockCarriesOpticsAndHfov() {
        val camera = CameraInfoFile.camera(optics, "moto g86", "15")
        assertEquals("0", (camera["camera_id"] as JsonPrimitive).content)
        assertTrue((camera["hfov_portrait_deg"] as JsonPrimitive).content.toDouble() in 35.0..80.0)
        assertEquals(5, (camera["lens_intrinsic_calibration"] as JsonArray).size)
        assertEquals(JsonNull, camera["main_camera_warning"])
    }

    @Test fun missingIntrinsicsAreNullNotInvented() =
        assertEquals(JsonNull, CameraInfoFile.camera(CameraOptics("0", 5.0, 6.4, 4.8, null, 0, 0, "UNKNOWN", 1f, 0, 0), "m", "15")["lens_intrinsic_calibration"])

    @Test fun mergeKeepsEarlierClipsAndOverwritesSameId() {
        val camera = CameraInfoFile.camera(optics, "m", "15")
        val first = CameraInfoFile.merge(null, camera, "real_01", clip(true))
        val second = CameraInfoFile.merge(first, camera, "real_02", clip(false))
        val clips = second["clips"] as JsonObject
        assertEquals(setOf("real_01", "real_02"), clips.keys)
        assertEquals(JsonPrimitive(true), (clips["real_01"] as JsonObject)["stabilization_off_honoured"])
        assertEquals(JsonPrimitive(false), (clips["real_02"] as JsonObject)["stabilization_off_honoured"])
        assertEquals(setOf("real_02"), ((CameraInfoFile.without(second, "real_01"))["clips"] as JsonObject).keys)
    }
}
