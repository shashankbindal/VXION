package com.vixion.geometry

import android.util.Log
import com.vixion.fusion.FusionEngine
import com.vixion.fusion.GateReport
import com.vixion.fusion.GeometryEvidence
import com.vixion.fusion.HomographyStats
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.features.Features
import org.opencv.geometry.Geometry
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import java.util.Locale
import kotlin.math.hypot

/** Per-keypoint result for the debug overlay: start position, observed flow and translational parallax flow. */
class FlowVector(val x0: Float, val y0: Float, val dx: Float, val dy: Float, val parallaxPx: Double)

/** Everything a finished sweep yields: fusion inputs plus the per-ROI-keypoint data the depth stage needs. */
class SweepGeometry(
    val evidence: GeometryEvidence,
    /** ROI keypoint start positions as interleaved x,y pairs. */
    val roiStart: DoubleArray,
    /** Translational parallax magnitude (inverse-depth proxy) per ROI keypoint, index-aligned with [roiStart]. */
    val roiParallaxPx: DoubleArray,
    val flowVectors: List<FlowVector>,
    val roiFitMethod: String?,
    val rotationDeg: Double,
    val observedHorizontalPx: Double,
    /** Median sideways shift with the gyro rotation removed ([horizontalRoiDisplacementPx] with compensation); NaN if undefined. */
    val compensatedHorizontalPx: Double,
)

/**
 * Sparse Lucas-Kanade tracker over one sweep. Keypoints are detected once on the keyframe (inside the ROI and in the
 * surrounding border) and followed frame to frame; gyro rotation is accumulated alongside so it can be cancelled.
 * Native Mats are released by [close]; call it the moment the sweep ends.
 */
class SweepTracker(
    private val intrinsics: CameraIntrinsics,
    val roi: Roi,
    private val gyro: GyroBuffer,
    private val config: GeometryConfig,
    private val fusion: FusionEngine,
) : AutoCloseable {

    private val previous = Mat()
    private var frameWidth = 0
    private var frameHeight = 0
    private var previousTimestampNs = 0L
    private var bodyRotation: Mat3 = GyroMath.IDENTITY

    private var start = FloatArray(0) // x,y pairs at the keyframe
    private var current = FloatArray(0) // x,y pairs at the latest frame
    private var inRoi = BooleanArray(0)

    val trackedCount: Int get() = inRoi.size

    /** Detects keypoints on [gray] (the keyframe). */
    fun start(gray: Mat, timestampNs: Long) {
        gray.copyTo(previous)
        frameWidth = gray.cols()
        frameHeight = gray.rows()
        previousTimestampNs = timestampNs
        bodyRotation = GyroMath.IDENTITY

        val roiMask = Mat.zeros(gray.size(), CvType.CV_8UC1)
        Imgproc.rectangle(roiMask, Point(roi.left.toDouble(), roi.top.toDouble()), Point(roi.right - 1.0, roi.bottom - 1.0), Scalar(255.0), Imgproc.FILLED)
        val borderMask = Mat()
        Core.bitwise_not(roiMask, borderMask)

        val roiPoints = detect(gray, roiMask, config.maxRoiCorners)
        val borderPoints = detect(gray, borderMask, config.maxBorderCorners)
        roiMask.release()
        borderMask.release()

        start = roiPoints + borderPoints
        current = start.copyOf()
        inRoi = BooleanArray(start.size / 2) { it < roiPoints.size / 2 }
    }

    /**
     * Follows keypoints into [gray] and accumulates the gyro rotation since the previous frame.
     * Returns the mean ROI flow speed in pixels per second, or null when no ROI keypoint survived.
     */
    fun track(gray: Mat, timestampNs: Long): Double? {
        if (trackedCount == 0) return null
        bodyRotation = GyroMath.multiply(bodyRotation, gyro.rotationBetween(previousTimestampNs, timestampNs))

        val prevPts = toMat(current)
        val nextPts = MatOfPoint2f()
        val status = MatOfByte()
        val err = MatOfFloat()
        val window = Size(config.lkWindowPx, config.lkWindowPx)
        val criteria = TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 30, 0.01)
        Video.calcOpticalFlowPyrLK(previous, gray, prevPts, nextPts, status, err, window, config.lkPyramidLevels, criteria)

        val backPts = MatOfPoint2f()
        val backStatus = MatOfByte()
        val backErr = MatOfFloat()
        Video.calcOpticalFlowPyrLK(gray, previous, nextPts, backPts, backStatus, backErr, window, config.lkPyramidLevels, criteria)

        val next = FloatArray(current.size).also { nextPts.toFloatArray(it) }
        val back = FloatArray(current.size).also { backPts.toFloatArray(it) }
        val ok = status.toArray()
        val backOk = backStatus.toArray()
        prevPts.release(); nextPts.release(); status.release(); err.release(); backPts.release(); backStatus.release(); backErr.release()

        // Same survival rule as the spike's track_keypoints: both LK passes succeed, round trip < threshold, still in frame.
        val keep = BooleanArray(inRoi.size) { i ->
            val x = next[2 * i]
            val y = next[2 * i + 1]
            ok[i].toInt() != 0 && backOk[i].toInt() != 0 &&
                hypot(back[2 * i] - current[2 * i], back[2 * i + 1] - current[2 * i + 1]) < config.maxForwardBackwardErrorPx &&
                x >= 0 && x < frameWidth && y >= 0 && y < frameHeight
        }
        var flowSum = 0.0
        var flowCount = 0
        for (i in keep.indices) if (keep[i] && inRoi[i]) {
            flowSum += hypot(next[2 * i] - current[2 * i], next[2 * i + 1] - current[2 * i + 1])
            flowCount++
        }

        val survivors = keep.count { it }
        val newStart = FloatArray(survivors * 2)
        val newCurrent = FloatArray(survivors * 2)
        val newInRoi = BooleanArray(survivors)
        var o = 0
        for (i in keep.indices) if (keep[i]) {
            newStart[2 * o] = start[2 * i]; newStart[2 * o + 1] = start[2 * i + 1]
            newCurrent[2 * o] = next[2 * i]; newCurrent[2 * o + 1] = next[2 * i + 1]
            newInRoi[o] = inRoi[i]
            o++
        }
        start = newStart; current = newCurrent; inRoi = newInRoi

        val dtSeconds = (timestampNs - previousTimestampNs) * 1e-9
        gray.copyTo(previous)
        previousTimestampNs = timestampNs
        return if (flowCount == 0 || dtSeconds <= 0) null else flowSum / flowCount / dtSeconds
    }

    /** ROI keypoints still tracked. */
    val roiTrackedCount: Int get() = inRoi.count { it }

    /** Absolute median of signed x displacement, so opposite motion across tracks does not fill the guide. */
    fun horizontalRoiDisplacementPx(compensateRotation: Boolean = false): Double {
        val rotation = if (compensateRotation) GyroMath.rotationHomography(intrinsics, bodyRotation) else null
        val offsets = DoubleArray(roiTrackedCount)
        var tracked = 0
        for (i in inRoi.indices) if (inRoi[i]) {
            val x = start[2 * i].toDouble()
            val reference = if (rotation == null) x else {
                GyroMath.projectCameraRay(rotation, x, start[2 * i + 1].toDouble())?.first ?: return Double.NaN
            }
            offsets[tracked++] = current[2 * i] - reference
        }
        return kotlin.math.abs(Residuals.median(offsets))
    }

    /** Coverage on the original keyframe. Lost tracks cannot recover in later frames. */
    fun roiQuadrantCounts(): IntArray {
        val counts = IntArray(4)
        for (i in inRoi.indices) if (inRoi[i]) {
            counts[roi.quadrant(start[2 * i].toDouble(), start[2 * i + 1].toDouble())]++
        }
        return counts
    }

    /** Angle (rad) the camera has rotated since the keyframe according to the gyro. */
    fun accumulatedRotationRad(): Double = GyroMath.angle(bodyRotation)

    /**
     * Computes fusion inputs from the tracks. [gyroSynchronized] and [gateViolationFraction] come from the capture layer.
     */
    fun finish(gyroSynchronized: Boolean, gateViolationFraction: Double): SweepGeometry {
        val roiIdx = inRoi.indices.filter { inRoi[it] }
        val borderIdx = inRoi.indices.filter { !inRoi[it] }

        // a_i = pi(H_rot p0_i): keyframe positions with the camera rotation applied, so pN - a_i is translational flow.
        val hRot = GyroMath.rotationHomography(intrinsics, bodyRotation)
        val inverseRotation = GyroMath.invert(hRot)
        val derotated = DoubleArray(start.size)
        for (i in inRoi.indices) {
            val rotated = GyroMath.projectCameraRay(hRot, start[2 * i].toDouble(), start[2 * i + 1].toDouble())
            derotated[2 * i] = rotated?.first ?: Double.NaN
            derotated[2 * i + 1] = rotated?.second ?: Double.NaN
        }
        val roiStart = DoubleArray(roiIdx.size * 2)
        val parallax = DoubleArray(roiIdx.size)
        val vectors = ArrayList<FlowVector>(roiIdx.size)
        val quadrantCounts = roiQuadrantCounts()
        roiIdx.forEachIndexed { n, i ->
            val x0 = start[2 * i].toDouble()
            val y0 = start[2 * i + 1].toDouble()
            val dx = current[2 * i] - x0
            val dy = current[2 * i + 1] - y0
            roiStart[2 * n] = x0
            roiStart[2 * n + 1] = y0
            parallax[n] = hypot(current[2 * i] - derotated[2 * i], current[2 * i + 1] - derotated[2 * i + 1])
            vectors += FlowVector(x0.toFloat(), y0.toFloat(), dx.toFloat(), dy.toFloat(), parallax[n])
        }

        val covered = quadrantCounts.filter { it > 0 }
        val roiRegion = doubleArrayOf(roi.left.toDouble(), roi.top.toDouble(), roi.right.toDouble(), roi.bottom.toDouble())
        val frameRegion = doubleArrayOf(0.0, 0.0, frameWidth.toDouble(), frameHeight.toDouble())
        val roiFit = fit(roiIdx, derotated, roiRegion, hRot, inverseRotation)
        val borderFit = if (borderIdx.size >= config.minBorderKeypoints) fit(borderIdx, derotated, frameRegion, hRot, inverseRotation) else null
        val evidence = GeometryEvidence(
            roiKeypoints = roiIdx.size,
            quadrantsCovered = covered.size,
            minPointsInCoveredQuadrant = covered.minOrNull() ?: 0,
            lateralTranslationPx = Residuals.median(parallax),
            frameWidthPx = frameWidth,
            frameHeightPx = frameHeight,
            roiResidualPx = roiFit?.residualPx,
            borderResidualPx = borderFit?.residualPx,
            gyroSynchronized = gyroSynchronized,
            gateViolationFraction = gateViolationFraction,
            quadrantCounts = quadrantCounts.toList(),
            roiHomography = roiFit?.stats,
            borderHomography = borderFit?.stats,
        )
        // Everything needed to explain a diverged fit after the fact (adb logcat -s VIXION).
        Log.d(
            TAG,
            "geometry: K f=%.1f c=(%.1f, %.1f) gyro rotation %.2f deg | ROI %s | border %s".format(
                Locale.US, intrinsics.fx, intrinsics.cx, intrinsics.cy, Math.toDegrees(GyroMath.angle(bodyRotation)),
                roiFit?.describe() ?: "no fit (${roiIdx.size} pts)", borderFit?.describe() ?: "no fit (${borderIdx.size} pts)",
            ),
        )
        return SweepGeometry(
            evidence, roiStart, parallax, vectors, roiFit?.method,
            Math.toDegrees(GyroMath.angle(bodyRotation)), horizontalRoiDisplacementPx(), horizontalRoiDisplacementPx(compensateRotation = true),
        )
    }

    override fun close() {
        previous.release()
        start = FloatArray(0)
        current = FloatArray(0)
        inRoi = BooleanArray(0)
    }

    /** A RANSAC fit with its residual r_H and sanity statistics. */
    private class Fit(val h: Mat3?, val residualPx: Double, val stats: HomographyStats?, val method: String) {
        fun describe(): String =
            "%s H=[%s] %s".format(
                Locale.US, method, h?.joinToString(" ") { "%.4g".format(Locale.US, it) } ?: "invalid derotation",
                GateReport.homographyMeasured(residualPx, stats),
            )
    }

    /** Use the same all-track residual and forward support for every model, regardless of fitting direction. */
    private fun fit(
        indices: List<Int>,
        derotated: DoubleArray,
        region: DoubleArray,
        hRot: Mat3,
        inverseRotation: Mat3?,
    ): Fit? {
        if (indices.size < MIN_HOMOGRAPHY_POINTS) return null
        val derotatedPoints = DoubleArray(indices.size * 2) { derotated[2 * indices[it / 2] + it % 2] }
        if (inverseRotation == null || derotatedPoints.any { !it.isFinite() }) {
            return Fit(null, Double.NaN, null, "invalid_rotation")
        }
        val rawPoints = DoubleArray(indices.size * 2) { start[2 * indices[it / 2] + it % 2].toDouble() }
        val dstPoints = DoubleArray(indices.size * 2) { current[2 * indices[it / 2] + it % 2].toDouble() }

        fun measure(h: Mat3, method: String): Fit = Fit(
            h,
            Residuals.symmetricTransfer(h, derotatedPoints, dstPoints) ?: Double.NaN,
            Residuals.homographyStats(h, derotatedPoints, dstPoints, config.ransacReprojThresholdPx, region, frameWidth, frameHeight, hRot),
            method,
        )

        fun usable(candidate: Fit): Boolean =
            fusion.homographySane(candidate.residualPx, candidate.stats, frameWidth, frameHeight)

        val primary = fitRansac(derotatedPoints, dstPoints)?.let { measure(it, "derotated_forward") }
        if (primary != null && usable(primary)) return primary
        val minSupport = primary?.stats?.inliers ?: 0
        // The two image-plane fits avoid feeding extreme gyro-projected coordinates into the RANSAC solver.
        val raw = fitRansac(rawPoints, dstPoints)?.let { measure(GyroMath.multiply(it, inverseRotation), "image_forward") }
        if (raw != null && (raw.stats?.inliers ?: 0) >= minSupport && usable(raw)) return raw
        // A reverse fit has a different RANSAC error model. Recheck it in the original direction before using it.
        val reverse = fitRansac(dstPoints, rawPoints)?.let(GyroMath::invert)
            ?.let { measure(GyroMath.multiply(it, inverseRotation), "image_reverse") }
        if (reverse != null && (reverse.stats?.inliers ?: 0) >= minSupport && usable(reverse)) return reverse
        // Report the rejected original fit (or the first fit that was available) with its actual measurements.
        return primary ?: raw ?: reverse
    }

    private fun fitRansac(src: DoubleArray, dst: DoubleArray): Mat3? {
        fun points(values: DoubleArray) = MatOfPoint2f(*Array(values.size / 2) {
            Point(values[2 * it], values[2 * it + 1])
        })
        val from = points(src)
        val to = points(dst)
        try {
            val h = Geometry.findHomography(from, to, Geometry.RANSAC, config.ransacReprojThresholdPx)
            try {
                return if (h.empty()) null else DoubleArray(9).also { h.get(0, 0, it) }
            } finally {
                h.release()
            }
        } finally {
            from.release()
            to.release()
        }
    }

    private fun detect(gray: Mat, mask: Mat, maxCorners: Int): FloatArray {
        val corners = MatOfPoint()
        Features.goodFeaturesToTrack(gray, corners, maxCorners, config.cornerQuality, config.cornerMinDistancePx, mask)
        val points = corners.toArray()
        corners.release()
        return FloatArray(points.size * 2) { i -> (if (i % 2 == 0) points[i / 2].x else points[i / 2].y).toFloat() }
    }

    private fun toMat(points: FloatArray): MatOfPoint2f {
        val mat = MatOfPoint2f()
        mat.fromArray(*Array(points.size / 2) { Point(points[2 * it].toDouble(), points[2 * it + 1].toDouble()) })
        return mat
    }

    private fun MatOfPoint2f.toFloatArray(out: FloatArray) {
        val pts = toArray()
        for (i in pts.indices) { out[2 * i] = pts[i].x.toFloat(); out[2 * i + 1] = pts[i].y.toFloat() }
    }

    private companion object {
        const val MIN_HOMOGRAPHY_POINTS = 4
        const val TAG = "VIXION"
    }
}
