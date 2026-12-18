package com.vixion

import android.app.Application
import com.vixion.capture.CaptureConfig
import com.vixion.depth.DepthEstimator
import com.vixion.fusion.FusionConfig
import com.vixion.geometry.GeometryConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.opencv.android.OpenCVLoader

/** Application root: loads OpenCV and pre-warms the ONNX depth session in the background at launch. */
class VixionApp : Application() {

    val captureConfig = CaptureConfig()
    val geometryConfig = GeometryConfig()
    val fusionConfig = if (BuildConfig.DEPTH_VETO) FusionConfig.WITH_DEPTH_VETO else FusionConfig()
    val depthEstimator by lazy { DepthEstimator(this) }

    /** False when the native OpenCV library could not be loaded; the sweep cannot run then. */
    var openCvReady = false
        private set

    override fun onCreate() {
        super.onCreate()
        openCvReady = OpenCVLoader.initLocal()
        // Geometry-only default: the ~100 MB model is not loaded unless the depth path is enabled.
        if (fusionConfig.useDepth) CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { depthEstimator.warmUp() }
    }
}
