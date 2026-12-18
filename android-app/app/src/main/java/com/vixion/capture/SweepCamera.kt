package com.vixion.capture

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.vixion.geometry.AnalysisFrame
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Optics facts read from Camera2 characteristics, used to build intrinsics and judge gyro synchronisation. */
data class CameraFacts(
    val focalLengthMm: Double,
    val sensorLongSideMm: Double,
    /** True when frame timestamps share the gyro clock (SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME). */
    val timestampsRealtime: Boolean,
)

/**
 * Owns the CameraX use cases. Preview and still capture stay bound while the screen is visible; the 60 fps analysis
 * stream is only bound for the duration of a sweep and unbound the instant it ends.
 */
class SweepCamera(private val context: Context, private val config: CaptureConfig) {

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var owner: LifecycleOwner? = null
    private var analysis: ImageAnalysis? = null

    private val preview = Preview.Builder().build()
    private val imageCapture = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .setTargetRotation(Surface.ROTATION_0)
        .build()

    /** Single thread, so frames are processed in order. */
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "vixion-analysis") }

    suspend fun bind(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        val cameraProvider = provider ?: ProcessCameraProvider.awaitInstance(context).also { provider = it }
        owner = lifecycleOwner
        preview.surfaceProvider = previewView.surfaceProvider
        bindUseCases(cameraProvider, analysis)
    }

    /** Binds the analysis stream; frames go to [analyzer] on [analysisExecutor] until [stopAnalysis]. */
    fun startAnalysis(analyzer: ImageAnalysis.Analyzer) {
        val cameraProvider = checkNotNull(provider) { "camera not bound" }
        val useCase = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    // 4:3 = the full sensor, the same field of view as the recorder's 4:3 calibration video.
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            // Sensor orientation (landscape); CameraX delivers it rotated upright, AnalysisFrame size.
                            Size(AnalysisFrame.HEIGHT_PX, AnalysisFrame.WIDTH_PX),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build(),
            )
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageRotationEnabled(true)
            .setTargetRotation(Surface.ROTATION_0)
            .build()
        useCase.setAnalyzer(analysisExecutor, analyzer)
        analysis = useCase
        bindUseCases(cameraProvider, useCase)
    }

    fun stopAnalysis() {
        val useCase = analysis ?: return
        useCase.clearAnalyzer()
        provider?.unbind(useCase)
        analysis = null
    }

    suspend fun captureStill(): ByteArray = suspendCancellableCoroutine { continuation ->
        imageCapture.takePicture(
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val buffer = image.planes[0].buffer
                    val jpeg = ByteArray(buffer.remaining()).also { buffer.get(it) }
                    image.close()
                    continuation.resume(jpeg)
                }

                override fun onError(exception: ImageCaptureException) = continuation.resumeWithException(exception)
            },
        )
    }

    fun facts(): CameraFacts? {
        val characteristics = camera?.cameraInfo?.cameraCharacteristics ?: return null
        val focal = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val sensor = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val source = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
        return CameraFacts(
            focalLengthMm = focal.toDouble(),
            sensorLongSideMm = maxOf(sensor.width, sensor.height).toDouble(),
            timestampsRealtime = source == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME,
        )
    }

    fun release() {
        stopAnalysis()
        provider?.unbindAll()
        analysisExecutor.shutdown()
    }

    private fun bindUseCases(cameraProvider: ProcessCameraProvider, analysisUseCase: ImageAnalysis?) {
        val lifecycleOwner = checkNotNull(owner) { "camera not bound" }
        val useCases = listOfNotNull(preview, imageCapture, analysisUseCase)
        if (analysisUseCase == null) {
            camera = cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, session(useCases, null))
            return
        }
        // Fastest first. Many devices list 60 fps but refuse it with preview + still + analysis (the Moto g86 caps this
        // combination at 30); letting CameraX choose then yields a variable [5, 30] range that drops to ~20 fps indoors,
        // so a fixed lower range is tried before giving up the rate entirely.
        for (range in frameRateCandidates()) {
            try {
                camera = cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, session(useCases, range))
                Log.d(TAG, "analysis stream: AE fps range $range")
                return
            } catch (unsupported: IllegalArgumentException) {
                Log.d(TAG, "analysis stream: $range refused (${unsupported.message})")
            }
        }
        Log.d(TAG, "analysis stream: camera picks the rate")
        camera = cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, session(useCases, null))
    }

    /**
     * Optical and electronic stabilisation are requested off, as in the calibration Recorder: OIS moves the image
     * against the hand rotation the gyro measures, so gyro de-rotation would then be wrong by the OIS correction.
     */
    private fun session(useCases: List<androidx.camera.core.UseCase>, frameRate: Range<Int>?): SessionConfig {
        val builder = SessionConfig.Builder(useCases)
        frameRate?.let(builder::setFrameRateRange)
        builder.camera2Interop {
            setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        }
        return builder.build()
    }

    /** Supported AE ranges not above the target, fastest (then highest floor) first. */
    private fun frameRateCandidates(): List<Range<Int>> {
        val characteristics = checkNotNull(camera?.cameraInfo?.cameraCharacteristics) { "camera not bound" }
        val ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        return ranges.filter { it.upper <= config.targetFps && it.upper >= MIN_USEFUL_FPS }
            .sortedWith(compareByDescending<Range<Int>> { it.upper }.thenByDescending { it.lower })
    }

    private companion object {
        const val TAG = "VIXION"
        const val MIN_USEFUL_FPS = 24
    }
}
