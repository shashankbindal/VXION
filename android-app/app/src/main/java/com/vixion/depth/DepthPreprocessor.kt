package com.vixion.depth

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** Image to model-input maths for Depth Anything V2 (ViT patch size 14, ImageNet normalisation). Pure Kotlin. */
object DepthPreprocessor {
    const val PATCH = 14
    /** 18 patches; larger is slower on CPU, smaller loses detail. UNTUNED. feasibility-spike `Params.depth_short_side`. */
    const val SHORT_SIDE = 252

    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /** (width, height) with the frame's aspect ratio, short side [SHORT_SIDE], both multiples of [PATCH]. */
    fun inputSize(frameWidth: Int, frameHeight: Int): Pair<Int, Int> {
        val scale = SHORT_SIDE.toDouble() / minOf(frameWidth, frameHeight)
        fun snap(side: Int) = maxOf(1, (side * scale / PATCH).roundToInt()) * PATCH
        return Pair(snap(frameWidth), snap(frameHeight))
    }

    /** Interleaved RGBA bytes (an OpenCV CV_8UC4 Mat) to a planar RGB CHW float array with ImageNet mean and std. */
    fun toChw(rgba: ByteArray, width: Int, height: Int): FloatArray {
        require(rgba.size == 4 * width * height) { "byte count does not match size" }
        val plane = width * height
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            for (c in 0..2) out[c * plane + i] = ((rgba[4 * i + c].toInt() and 0xFF) / 255f - MEAN[c]) / STD[c]
        }
        return out
    }

    /** Range floor as a fraction of |median|: stops noise on a flat map being stretched to full range. */
    internal const val MIN_RANGE_FRAC = 0.25

    /**
     * Mirrors feasibility-spike `normalize_depth`: (v - p2) / max(p98 - p2, 0.25 * |median|, 1e-6), with numpy's
     * linear-interpolated percentiles, so `depth_variance` and the flat-scene threshold mean the same on both sides.
     */
    fun normalise(values: FloatArray): FloatArray {
        if (values.isEmpty()) return values
        val sorted = values.copyOf().also { it.sort() }
        val lo = percentile(sorted, 2.0)
        val scale = maxOf(percentile(sorted, 98.0) - lo, MIN_RANGE_FRAC * abs(percentile(sorted, 50.0)), 1e-6)
        return FloatArray(values.size) { ((values[it] - lo) / scale).toFloat() }
    }

    /** numpy.percentile(method="linear") of an ascending array. */
    internal fun percentile(sorted: FloatArray, p: Double): Double {
        val position = p / 100.0 * (sorted.size - 1)
        val below = floor(position).toInt()
        val above = minOf(below + 1, sorted.size - 1)
        return sorted[below] + (position - below) * (sorted[above] - sorted[below])
    }
}
