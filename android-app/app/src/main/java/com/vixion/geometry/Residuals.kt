package com.vixion.geometry

import com.vixion.fusion.HomographyStats
import kotlin.math.hypot

/** Planar-homography residual maths, kept separate from OpenCV so it is unit testable. */
object Residuals {

    /**
     * Mean symmetric transfer error of homography [h] mapping [src] to [dst] (interleaved x,y pairs):
     * for each pair the average of |H u0 - uN| and |H^-1 uN - u0|. Null when [h] is singular or no pair is valid.
     */
    fun symmetricTransfer(h: Mat3, src: DoubleArray, dst: DoubleArray): Double? {
        require(src.size == dst.size && src.size % 2 == 0) { "point arrays must be equal-length x,y pairs" }
        val inverse = GyroMath.invert(h) ?: return null
        var sum = 0.0
        for (i in 0 until src.size / 2) {
            val forward = GyroMath.project(h, src[2 * i], src[2 * i + 1]) ?: return Double.NaN
            val backward = GyroMath.project(inverse, dst[2 * i], dst[2 * i + 1]) ?: return Double.NaN
            val fwdErr = hypot(forward.first - dst[2 * i], forward.second - dst[2 * i + 1])
            val bwdErr = hypot(backward.first - src[2 * i], backward.second - src[2 * i + 1])
            sum += (fwdErr + bwdErr) / 2
        }
        return if (src.isEmpty()) null else sum / (src.size / 2)
    }

    /**
     * Sanity measurements of homography [h] fitted to [src] -> [dst] over the region [left, top, right, bottom] the
     * sources were drawn from, for a [frameWidth] x [frameHeight] frame. Mirrors feasibility-spike `flow.homography_stats`.
     * Inliers use OpenCV's RANSAC rule: forward error |H src - dst| <= [inlierThresholdPx].
     */
    fun homographyStats(
        h: Mat3,
        src: DoubleArray,
        dst: DoubleArray,
        inlierThresholdPx: Double,
        region: DoubleArray,
        frameWidth: Int,
        frameHeight: Int,
        sourceTransform: Mat3 = GyroMath.IDENTITY,
    ): HomographyStats {
        require(src.size == dst.size && src.size % 2 == 0) { "point arrays must be equal-length x,y pairs" }
        require(region.size == 4) { "region is left, top, right, bottom" }
        var inliers = 0
        for (i in 0 until src.size / 2) {
            val p = GyroMath.project(h, src[2 * i], src[2 * i + 1]) ?: continue
            if (hypot(p.first - dst[2 * i], p.second - dst[2 * i + 1]) <= inlierThresholdPx) inliers++
        }
        // The box is in keyframe coordinates, while the fit consumes rotation-compensated points.
        val map = GyroMath.multiply(h, sourceTransform)
        val (left, top, right, bottom) = region.toList()
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2
        fun w(x: Double, y: Double) = map[6] * x + map[7] * y + map[8]
        val wc = w(cx, cy)
        val points = src.size / 2
        if (wc == 0.0 || !wc.isFinite()) return HomographyStats(inliers, points, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)
        val (a, b, c, d, e) = map.toList()
        val f = map[5]
        val g = map[6]
        val j = map[7]
        val k = map[8]
        val det = a * (e * k - f * j) - b * (d * k - f * g) + c * (d * j - e * g)
        fun distortion(x: Double, y: Double, px: Double, py: Double): Double {
            val jacobianNumerator = doubleArrayOf(a - px * g, b - px * j, d - py * g, e - py * j)
            return jacobianNumerator.sumOf { it * it } / kotlin.math.abs(det / w(x, y))
        }
        val center = GyroMath.project(map, cx, cy)
        var maxDistortion = center?.let { distortion(cx, cy, it.first, it.second) } ?: Double.POSITIVE_INFINITY
        var minW = Double.POSITIVE_INFINITY
        var outside = 0.0
        for ((x, y) in listOf(left to top, right to top, left to bottom, right to bottom)) {
            val ratio = w(x, y) / wc
            minW = minOf(minW, ratio)
            val mapped = if (ratio > 0) GyroMath.project(map, x, y) else null
            if (mapped == null) {
                outside = Double.POSITIVE_INFINITY
                maxDistortion = Double.POSITIVE_INFINITY
            } else {
                maxDistortion = maxOf(maxDistortion, distortion(x, y, mapped.first, mapped.second))
                outside = maxOf(outside, hypot(maxOf(0.0, -mapped.first, mapped.first - frameWidth), maxOf(0.0, -mapped.second, mapped.second - frameHeight)))
            }
        }
        return HomographyStats(inliers, points, det / (wc * wc * wc), minW, outside, maxDistortion)
    }

    fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sortedArray()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }
}
