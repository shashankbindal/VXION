package com.vixion.geometry

/**
 * The one frame geometry every pixel threshold is defined in: upright portrait, 4:3, i.e. the full field of view of a
 * 4:3 sensor (Camera2 only crops outputs whose aspect differs from the active array). The ImageAnalysis stream is
 * resampled to exactly this size, the recorder captures 4:3 video, and feasibility-spike area-resamples recorded
 * frames to this size, so thresholds calibrated in Python transfer unchanged. Pinned by contracts/analysis_geometry.json.
 */
object AnalysisFrame {
    const val WIDTH_PX = 480
    const val HEIGHT_PX = 640

    /** True when a frame of any orientation has the analysis aspect (3:4 / 4:3), so it shows the same sensor area. */
    fun hasAnalysisAspect(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && minOf(width, height).toLong() * HEIGHT_PX == maxOf(width, height).toLong() * WIDTH_PX
}
