package com.vixion.recorder

import android.content.Context
import android.os.Build
import com.vixion.capture.CaptureConfig
import com.vixion.capture.CoachingGate
import com.vixion.capture.GyroSensor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import kotlin.math.sqrt

/**
 * Records one calibration clip: an MP4 and a raw gyro CSV from the same tap, then appends the manifest row and the
 * per-clip camera info. The gyro stream is registered only for the duration of the clip and released right after.
 */
class ClipRecorder(
    private val context: Context,
    private val camera: ClipCamera,
    private val store: ClipStore,
    private val captureConfig: CaptureConfig,
) {
    private val _tilting = MutableStateFlow(false)

    /** Live "Slide sideways, don't tilt" gate, driven by the gyro (the image-based gates need an analysis stream). */
    val tilting: StateFlow<Boolean> = _tilting.asStateFlow()

    suspend fun record(request: ClipRequest): ClipRecord {
        val samples = ArrayList<RawGyroSample>(INITIAL_SAMPLE_CAPACITY)
        var measuring = false
        var measured = 0
        var violations = 0
        val gyro = GyroSensor(context) { timestampNs, x, y, z ->
            val tilting = CoachingGate.isTilting(sqrt((x * x + y * y + z * z).toDouble()), captureConfig)
            _tilting.value = tilting
            synchronized(samples) {
                samples += RawGyroSample(timestampNs, x, y, z)
                if (measuring) {
                    measured++
                    if (tilting) violations++
                }
            }
        }
        check(gyro.start()) { "This phone has no usable gyroscope" }

        val clipId = store.nextId(request)
        val video = store.videoFile(clipId)
        val outcome = try {
            camera.lockExposureAndFocus()
            synchronized(samples) { measuring = true }
            camera.record(video, captureConfig.recorderMaxDurationMs)
        } finally {
            gyro.stop()
            _tilting.value = false
            camera.unlock()
        }
        if (outcome.errorCode != null) {
            video.delete()
            throw IOException("Video recording failed (CameraX error ${outcome.errorCode})")
        }

        val optics = camera.optics()
        val alignment = TimestampAlignment.originNs(
            startEventNs = outcome.startEventNs,
            frameTimestampsNs = outcome.frameTimestampsNs,
            timestampsRealtime = optics?.timestampSource == "REALTIME",
            framePeriodNs = FRAME_PERIOD_NS,
        )
        val rows = store.gyroFile(clipId).bufferedWriter().use { GyroCsv.write(it, synchronized(samples) { samples.toList() }, alignment.originNs) }
        store.append(clipId, request, hasGyro = rows > 0)
        optics?.let { writeCameraInfo(it, clipId, outcome, alignment.method, violations, measured, rows) }
        return store.list().first { it.clipId == clipId }
    }

    private fun writeCameraInfo(
        optics: CameraOptics,
        clipId: String,
        outcome: RecordingOutcome,
        method: TimestampAlignment.AlignmentMethod,
        violations: Int,
        measured: Int,
        rows: Int,
    ) {
        val file = java.io.File(store.directory, CameraInfoFile.NAME)
        val observation = ClipObservation(
            stabilization = StabilizationReport.evaluate(outcome.observation),
            alignmentMethod = method.name,
            tiltGateViolationFraction = if (measured == 0) 0.0 else violations.toDouble() / measured,
            gyroRows = rows,
        )
        val merged = CameraInfoFile.merge(CameraInfoFile.read(file), CameraInfoFile.camera(optics, Build.MODEL, Build.VERSION.RELEASE), clipId, CameraInfoFile.clip(observation))
        CameraInfoFile.write(file, merged)
    }

    /** Deletes a clip's files, manifest row and camera-info entry. */
    fun delete(clipId: String) {
        store.delete(clipId)
        val file = java.io.File(store.directory, CameraInfoFile.NAME)
        CameraInfoFile.read(file)?.let { CameraInfoFile.write(file, CameraInfoFile.without(it, clipId)) }
    }

    /** Ends the clip early (manual stop); [record] returns once the file is finalised. */
    fun stop() = camera.stopRecording()

    companion object {
        private const val INITIAL_SAMPLE_CAPACITY = 2_048
        private const val FRAME_PERIOD_NS = 33_333_333L
    }
}
