package com.vixion.depth

import android.graphics.Bitmap
import android.graphics.Color

/** Relative inverse-depth map from the model, percentile-normalised ([DepthPreprocessor.normalise]), plus how it was produced. */
class DepthMap(
    private val values: FloatArray,
    val width: Int,
    val height: Int,
    val backend: String,
    val inferenceMs: Long,
) {
    /**
     * Bilinear sample at a frame-space position with the pixel-centre convention and edge clamping, as
     * feasibility-spike `sample_depth` (scipy map_coordinates, order 1, mode "nearest").
     */
    fun sample(x: Double, y: Double, frameWidth: Int, frameHeight: Int): Double {
        val mx = ((x + 0.5) * width / frameWidth - 0.5).coerceIn(0.0, width - 1.0)
        val my = ((y + 0.5) * height / frameHeight - 0.5).coerceIn(0.0, height - 1.0)
        val x0 = mx.toInt()
        val y0 = my.toInt()
        val x1 = minOf(x0 + 1, width - 1)
        val y1 = minOf(y0 + 1, height - 1)
        val tx = mx - x0
        val ty = my - y0
        val top = values[y0 * width + x0] * (1 - tx) + values[y0 * width + x1] * tx
        val bottom = values[y1 * width + x0] * (1 - tx) + values[y1 * width + x1] * tx
        return top * (1 - ty) + bottom * ty
    }

    /** Heatmap for the judge view, stretched to the map's own min-max so structure is visible. Caller recycles it. */
    fun toHeatmap(): Bitmap {
        val min = values.min()
        val range = (values.max() - min).takeIf { it > 0f } ?: 1f
        val pixels = IntArray(values.size) { i ->
            val t = (values[i] - min) / range
            Color.HSVToColor(floatArrayOf((1f - t) * 240f, 1f, 1f)) // blue = far, red = near
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
