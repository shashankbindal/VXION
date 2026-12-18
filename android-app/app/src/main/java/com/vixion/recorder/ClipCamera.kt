package com.vixion.recorder

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import androidx.camera.camera2.interop.applyCamera2Interop
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.camera2.interop.cameraId
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Outcome of one recording: when it started on the sensor clock, what the camera reported, and any error code. */
class RecordingOutcome(
    val startEventNs: Long,
    val observation: StabilizationObservation,
    val frameTimestampsNs: List<Long>,
    val errorCode: Int?,
)

/**
 * CameraX preview + 4:3 FHD (1440x1080 where supported) 30 fps video for calibration clips. 4:3 is the full sensor, the
 * same field of view as the app's ImageAnalysis frame (see AnalysisFrame); a 16:9 video would be a crop of it. Electronic and optical stabilisation are requested off
 * through Camera2 interop, and the values the camera actually applies are read back from every CaptureResult, because
 * some devices ignore the request.
 */
class ClipCamera(private val context: Context) {

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null

    private val preview = Preview.Builder().build()
    private val recorder = Recorder.Builder()
        .setAspectRatio(AspectRatio.RATIO_4_3)
        .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
        .build()
    private val videoCapture = VideoCapture.withOutput(recorder)
    private val results = ResultCollector()
    private val resultExecutor = Executors.newSingleThreadExecutor { Thread(it, "vixion-clip-results") }
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Live stabilisation state of the preview stream, so a dishonoured "off" is visible before recording. */
    val stabilization: StateFlow<StabilizationStatus> = results.status

    suspend fun bind(owner: LifecycleOwner, previewView: PreviewView) {
        val cameraProvider = provider ?: ProcessCameraProvider.awaitInstance(context).also { provider = it }
        cameraProvider.unbindAll()
        preview.surfaceProvider = previewView.surfaceProvider
        val builder = SessionConfig.Builder(listOf(preview, videoCapture))
        thirtyFps()?.let(builder::setFrameRateRange)
        builder.camera2Interop {
            setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            setRepeatingCaptureCallback(resultExecutor, results)
        }
        camera = cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, builder.build())
    }

    /** Focuses and meters on the frame centre, then freezes exposure and white balance for the clip. */
    suspend fun lockExposureAndFocus() {
        val control = checkNotNull(camera) { "camera not bound" }.cameraControl
        val centre = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)
        control.startFocusAndMetering(FocusMeteringAction.Builder(centre).disableAutoCancel().build()).await()
        control.applyCamera2Interop {
            setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
            setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
        }
    }

    suspend fun unlock() {
        val control = camera?.cameraControl ?: return
        control.applyCamera2Interop {
            clearCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK)
            clearCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK)
        }
        control.cancelFocusAndMetering()
    }

    /** The recording in progress, so [stopRecording] can end it early. Main thread only. */
    private var current: Recording? = null

    /** Ends the recording in progress now (the user's "Stop"); [record] then returns as usual. No-op when idle. */
    fun stopRecording() {
        mainHandler.post { current?.stop() }
    }

    /** Records up to [durationMs] of video into [file] and suspends until the file is finalised. */
    suspend fun record(file: File, durationMs: Long): RecordingOutcome = suspendCancellableCoroutine { continuation ->
        results.beginWindow()
        var startNs = 0L
        var active: Recording? = null
        val stop = Runnable { active?.stop() }
        active = recorder.prepareRecording(context, FileOutputOptions.Builder(file).build())
            .start(ContextCompat.getMainExecutor(context)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        startNs = SystemClock.elapsedRealtimeNanos()
                        mainHandler.postDelayed(stop, durationMs)
                    }
                    is VideoRecordEvent.Finalize -> {
                        mainHandler.removeCallbacks(stop)
                        current = null
                        val window = results.endWindow()
                        val error = event.error.takeIf { it != VideoRecordEvent.Finalize.ERROR_NONE }
                        continuation.resume(RecordingOutcome(startNs, window.observation, window.frameTimestampsNs, error))
                    }
                    else -> Unit
                }
            }
        current = active
        continuation.invokeOnCancellation {
            mainHandler.removeCallbacks(stop)
            active.stop()
        }
    }

    /** Optics of the bound camera, or null when it is not bound or does not report focal length and sensor size. */
    fun optics(): CameraOptics? {
        val bound = camera ?: return null
        val c = bound.cameraInfo.cameraCharacteristics
        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val size = videoCapture.resolutionInfo?.resolution
        return CameraOptics(
            cameraId = bound.cameraInfo.cameraId,
            focalLengthMm = focal.toDouble(),
            sensorWidthMm = sensor.width.toDouble(),
            sensorHeightMm = sensor.height.toDouble(),
            intrinsicCalibration = c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)?.map(Float::toDouble),
            activeArrayWidth = active?.width() ?: 0,
            activeArrayHeight = active?.height() ?: 0,
            timestampSource = if (c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) "REALTIME" else "UNKNOWN",
            zoomRatio = bound.cameraInfo.zoomState.value?.zoomRatio ?: 1f,
            videoWidth = size?.width ?: 0,
            videoHeight = size?.height ?: 0,
        )
    }

    /** Unbinds everything so the camera and its streams are free the moment the recorder screen is left. */
    fun release() {
        provider?.unbindAll()
        camera = null
    }

    private fun thirtyFps(): Range<Int>? {
        val ranges = camera?.cameraInfo?.cameraCharacteristics?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: provider?.availableCameraInfos?.firstOrNull()?.cameraCharacteristics?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        return ranges?.filter { it.upper == TARGET_FPS }?.maxByOrNull { it.lower }
    }

    private companion object {
        const val TARGET_FPS = 30
    }
}

/** Reads stabilisation modes and frame timestamps from every capture result; a "window" brackets one recording. */
private class ResultCollector : CameraCaptureSession.CaptureCallback() {
    class Window(val observation: StabilizationObservation, val frameTimestampsNs: List<Long>)

    private val _status = MutableStateFlow(StabilizationReport.evaluate(null))
    val status: StateFlow<StabilizationStatus> = _status.asStateFlow()

    private val videoModes = mutableSetOf<Int>()
    private val opticalModes = mutableSetOf<Int>()
    private val timestamps = mutableListOf<Long>()
    private var collecting = false

    @Synchronized
    fun beginWindow() {
        videoModes.clear(); opticalModes.clear(); timestamps.clear()
        collecting = true
    }

    @Synchronized
    fun endWindow(): Window {
        collecting = false
        return Window(StabilizationObservation(videoModes.toSet(), opticalModes.toSet()), timestamps.toList())
    }

    @Synchronized
    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
        val video = result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)
        val optical = result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)
        if (collecting) {
            video?.let(videoModes::add)
            optical?.let(opticalModes::add)
            result.get(CaptureResult.SENSOR_TIMESTAMP)?.let(timestamps::add)
        }
        val latest = StabilizationReport.evaluate(StabilizationObservation(setOfNotNull(video), setOfNotNull(optical)))
        if (latest != _status.value) _status.value = latest
    }
}

private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addListener(
        {
            try {
                continuation.resume(get())
            } catch (e: Exception) {
                continuation.resumeWithException(e.cause ?: e)
            }
        },
        Runnable::run,
    )
    continuation.invokeOnCancellation { cancel(false) }
}
