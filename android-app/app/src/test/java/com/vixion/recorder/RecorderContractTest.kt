package com.vixion.recorder

import com.vixion.Contracts
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Writes a clips folder exactly as the recorder does and compares it with contracts/recorder, which
 * feasibility-spike's tests/test_recorder_contract.py loads through the real extractor code.
 */
class RecorderContractTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun clipsFolderMatchesTheGoldenFilesThePythonExtractorReads() {
        val store = ClipStore(folder.root)
        val device = "moto g86 power 5G"
        store.append("real_01", ClipRequest.Dataset(ClipLabel.REAL, "desk, mug", device, ClipSplit.CALIBRATION), hasGyro = true)
        store.append("replay_01", ClipRequest.Dataset(ClipLabel.REPLAY, "laptop screen", device, ClipSplit.TEST), hasGyro = false)
        store.append("sanity_rotation_01", ClipRequest.Sanity(SanityKind.ROTATION_ONLY, device), hasGyro = true)

        // 200 Hz, device frame: 0.5 rad/s about +y and 0.2 rad/s about +z, starting 10 ms before the first frame.
        val samples = List(SAMPLES) { RawGyroSample(ORIGIN_NS - 10_000_000 + it * 5_000_000L, 0f, 0.5f, 0.2f) }
        store.gyroFile("real_01").bufferedWriter().use { GyroCsv.write(it, samples, ORIGIN_NS) }
        store.gyroFile("sanity_rotation_01").bufferedWriter().use { GyroCsv.write(it, samples, ORIGIN_NS) }

        val optics = CameraOptics("0", 5.0, 6.4, 4.8, listOf(3000.0, 3000.0, 2000.0, 1500.0, 0.0), 4000, 3000, "REALTIME", 1f, 1440, 1080)
        val observation = ClipObservation(StabilizationReport.evaluate(StabilizationObservation(setOf(0), setOf(0))), "FIRST_FRAME_SENSOR_TIMESTAMP", 0.05, SAMPLES - 2)
        val info = File(folder.root, CameraInfoFile.NAME)
        CameraInfoFile.write(info, CameraInfoFile.merge(null, CameraInfoFile.camera(optics, device, "15"), "real_01", CameraInfoFile.clip(observation)))

        for (name in listOf(ClipStore.MANIFEST, ClipStore.SANITY_MANIFEST, "real_01.csv", CameraInfoFile.NAME)) {
            Contracts.assertGolden("recorder/$name", File(folder.root, name).readText())
        }
    }

    private companion object {
        const val ORIGIN_NS = 5_000_000_000L
        const val SAMPLES = 243 // up to 1.2 s after the origin
    }
}
