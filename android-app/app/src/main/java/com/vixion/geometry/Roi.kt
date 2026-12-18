package com.vixion.geometry

import kotlin.math.roundToInt

/** Axis-aligned claimed-item region of interest in image pixels. */
data class Roi(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun contains(x: Double, y: Double): Boolean = x >= left && x < right && y >= top && y < bottom

    /** Quadrant index 0..3 (row-major) of a point inside the ROI. */
    fun quadrant(x: Double, y: Double): Int {
        val col = if (x < left + width / 2.0) 0 else 1
        val row = if (y < top + height / 2.0) 0 else 1
        return row * 2 + col
    }

    companion object {
        /** A centred box spanning [fraction] of each image dimension, as the spike's normalised ROI. */
        fun centered(imageWidth: Int, imageHeight: Int, fraction: Double): Roi {
            require(fraction in 0.1..1.0) { "fraction out of range" }
            val margin = (1 - fraction) / 2
            return Roi(
                (imageWidth * margin).roundToInt(),
                (imageHeight * margin).roundToInt(),
                (imageWidth * (1 - margin)).roundToInt(),
                (imageHeight * (1 - margin)).roundToInt(),
            )
        }
    }
}
