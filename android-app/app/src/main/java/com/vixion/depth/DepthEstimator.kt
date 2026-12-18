package com.vixion.depth

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import com.vixion.geometry.AnalysisFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileNotFoundException
import java.nio.FloatBuffer

sealed interface DepthStatus {
    /** Geometry-only operating point (FusionConfig.useDepth = false): the model is neither loaded nor needed. */
    data object Off : DepthStatus
    data object Loading : DepthStatus
    data class Ready(val backend: String) : DepthStatus
    /** The ~100 MB ONNX file is not bundled in git; see the `downloadDepthModel` Gradle task. */
    data object ModelMissing : DepthStatus
    data class Failed(val message: String) : DepthStatus
}

/** A sweep may start when the depth model is ready or deliberately off. */
val DepthStatus.allowsSweep: Boolean get() = this is DepthStatus.Ready || this === DepthStatus.Off

/**
 * Depth Anything V2 Small on ONNX Runtime. Create once, [warmUp] at app start, then [estimate] per capture.
 * [backends] are tried in order by [BackendFallback]; the default is the plain CPU provider (see [DepthBackend.XNNPACK]).
 */
class DepthEstimator(
    private val context: Context,
    private val backends: List<DepthBackend> = listOf(DepthBackend.CPU),
) : AutoCloseable {

    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = null
    private var backend = DepthBackend.CPU

    private val _status = MutableStateFlow<DepthStatus>(DepthStatus.Loading)
    val status: StateFlow<DepthStatus> = _status.asStateFlow()

    /** Loads the session and runs one throw-away inference so the first real capture does not pay the init cost. */
    suspend fun warmUp() = withContext(Dispatchers.Default) {
        if (session != null) return@withContext
        val model = try {
            modelFile()
        } catch (_: FileNotFoundException) {
            _status.value = DepthStatus.ModelMissing
            return@withContext
        }
        try {
            val opened = BackendFallback.firstWorking(backends) { candidate -> openWarm(model, candidate) }
            session = opened.value
            backend = opened.backend
            _status.value = DepthStatus.Ready(opened.backend.wireName)
        } catch (e: Exception) {
            _status.value = DepthStatus.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Blocking inference on the keyframe; call off the main thread and only after [status] is Ready. Preprocessing is
     * feasibility-spike `DepthAnythingV2.__call__`: aspect-kept patch-grid size, OpenCV INTER_AREA, ImageNet norm.
     */
    fun estimate(keyframe: Bitmap): DepthMap {
        val active = checkNotNull(session) { "depth model not ready" }
        val started = System.nanoTime()
        val (w, h) = DepthPreprocessor.inputSize(keyframe.width, keyframe.height)
        val rgba = ByteArray(4 * w * h)
        val full = Mat()
        val scaled = Mat()
        try {
            Utils.bitmapToMat(keyframe, full) // RGBA, CV_8UC4
            Imgproc.resize(full, scaled, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            scaled.get(0, 0, rgba)
        } finally {
            full.release()
            scaled.release()
        }
        val (outW, outH, raw) = run(active, DepthPreprocessor.toChw(rgba, w, h), w, h)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        return DepthMap(DepthPreprocessor.normalise(raw), outW, outH, backend.wireName, elapsedMs)
    }

    override fun close() {
        session?.close()
        session = null
    }

    /** Session on [candidate] plus one warm-up inference; closes the session and rethrows if either step fails. */
    private fun openWarm(model: File, candidate: DepthBackend): OrtSession {
        val opened = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(THREADS)
            if (candidate == DepthBackend.XNNPACK) options.addXnnpack(mapOf("intra_op_num_threads" to THREADS.toString()))
            environment.createSession(model.absolutePath, options)
        }
        try {
            val (w, h) = DepthPreprocessor.inputSize(WARM_UP_FRAME_WIDTH, WARM_UP_FRAME_HEIGHT)
            run(opened, FloatArray(3 * w * h), w, h)
        } catch (e: Exception) {
            opened.close()
            throw e
        }
        return opened
    }

    private fun run(active: OrtSession, chw: FloatArray, width: Int, height: Int): Triple<Int, Int, FloatArray> {
        val shape = longArrayOf(1, 3, height.toLong(), width.toLong())
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(chw), shape).use { input ->
            active.run(mapOf(active.inputNames.first() to input)).use { output ->
                val tensor = output[0] as OnnxTensor
                val dims = tensor.info.shape // [1, H, W] or [1, 1, H, W]
                val raw = FloatArray(tensor.floatBuffer.remaining()).also { tensor.floatBuffer.get(it) }
                return Triple(dims[dims.size - 1].toInt(), dims[dims.size - 2].toInt(), raw)
            }
        }
    }

    /** Copies the bundled asset to internal storage once so ONNX Runtime can memory-map it. */
    private fun modelFile(): File {
        val target = File(context.filesDir, MODEL_ASSET)
        val assetSize = try {
            context.assets.openFd(MODEL_ASSET).use { it.length }
        } catch (_: FileNotFoundException) {
            throw FileNotFoundException(MODEL_ASSET)
        }
        if (!target.exists() || target.length() != assetSize) {
            context.assets.open(MODEL_ASSET).use { input -> target.outputStream().use(input::copyTo) }
        }
        return target
    }

    companion object {
        const val MODEL_ASSET = "depth_anything_v2_small.onnx"
        private const val THREADS = 4
        private const val WARM_UP_FRAME_WIDTH = AnalysisFrame.WIDTH_PX
        private const val WARM_UP_FRAME_HEIGHT = AnalysisFrame.HEIGHT_PX
    }
}
