package com.vixion.geometry

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Row-major 3x3 matrix. */
typealias Mat3 = DoubleArray

/** One gyroscope reading, already expressed in the camera frame (x right, y down, z forward), rad/s. */
data class GyroSample(val timestampNs: Long, val wx: Double, val wy: Double, val wz: Double)

/**
 * Rotation math for gyro-compensated optical flow (spec 4.1). Pure Kotlin so it can be unit tested on the JVM.
 *
 * Convention: [integrate] returns the body rotation R_body of the camera between two instants, so that the
 * orientation at t1 is orientation(t0) * R_body. A static point's camera coordinates then change as
 * p1 = R_body^T * p0, which is the map R_{t->t+1} used in H_rot = K R_{t->t+1} K^-1.
 */
object GyroMath {

    val IDENTITY: Mat3 get() = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    /**
     * Android device axes (x right, y up, z out of the screen) to camera axes (x right, y down, z forward) for a
     * back camera in an upright portrait frame: x kept, y and z flipped.
     */
    fun deviceToCamera(x: Double, y: Double, z: Double): Triple<Double, Double, Double> = Triple(x, -y, -z)

    /** Rodrigues' formula: rotation by the vector (wx, wy, wz), whose norm is the angle in radians. */
    fun rotationFromVector(wx: Double, wy: Double, wz: Double): Mat3 {
        val angle = sqrt(wx * wx + wy * wy + wz * wz)
        if (angle < 1e-12) return IDENTITY
        val x = wx / angle
        val y = wy / angle
        val z = wz / angle
        val c = cos(angle)
        val s = sin(angle)
        val t = 1 - c
        return doubleArrayOf(
            t * x * x + c, t * x * y - s * z, t * x * z + s * y,
            t * x * y + s * z, t * y * y + c, t * y * z - s * x,
            t * x * z - s * y, t * y * z + s * x, t * z * z + c,
        )
    }

    fun multiply(a: Mat3, b: Mat3): Mat3 {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) {
            var sum = 0.0
            for (k in 0..2) sum += a[i * 3 + k] * b[k * 3 + j]
            r[i * 3 + j] = sum
        }
        return r
    }

    fun transpose(a: Mat3): Mat3 = doubleArrayOf(a[0], a[3], a[6], a[1], a[4], a[7], a[2], a[5], a[8])

    /** Rotation angle in radians of a rotation matrix. */
    fun angle(r: Mat3): Double = acos(((r[0] + r[4] + r[8] - 1) / 2).coerceIn(-1.0, 1.0))

    /**
     * Integrates [samples] (sorted by time) over [fromNs, toNs]: the angular velocity is linearly interpolated at
     * [fromNs], every sample strictly inside the window and [toNs], and each sub-interval rotates by its mid-rate.
     * Outside the sampled range the nearest sample's rate is held, so a frame a few ms past the newest reading still
     * rotates. Mirrors feasibility-spike `gyro.rotation_between` (np.interp clamping) step for step. Identity when
     * there are no samples or the window is empty.
     */
    fun integrate(samples: List<GyroSample>, fromNs: Long, toNs: Long): Mat3 {
        if (samples.isEmpty() || toNs <= fromNs) return IDENTITY
        var rotation = IDENTITY
        var previousNs = fromNs
        var previousRate = rateAt(samples, fromNs)
        fun stepTo(timeNs: Long, rate: DoubleArray) {
            val dt = (timeNs - previousNs) * 1e-9
            rotation = multiply(
                rotation,
                rotationFromVector(
                    (previousRate[0] + rate[0]) / 2 * dt,
                    (previousRate[1] + rate[1]) / 2 * dt,
                    (previousRate[2] + rate[2]) / 2 * dt,
                ),
            )
            previousNs = timeNs
            previousRate = rate
        }
        for (s in samples) if (s.timestampNs > fromNs && s.timestampNs < toNs) stepTo(s.timestampNs, doubleArrayOf(s.wx, s.wy, s.wz))
        stepTo(toNs, rateAt(samples, toNs))
        return rotation
    }

    /** Angular velocity at [timeNs]: linear between the bracketing samples, the nearest sample's value outside them. */
    private fun rateAt(samples: List<GyroSample>, timeNs: Long): DoubleArray {
        val first = samples.first()
        val last = samples.last()
        if (timeNs <= first.timestampNs) return doubleArrayOf(first.wx, first.wy, first.wz)
        if (timeNs >= last.timestampNs) return doubleArrayOf(last.wx, last.wy, last.wz)
        val after = samples.binarySearch { it.timestampNs.compareTo(timeNs) }.let { if (it >= 0) it else -it - 1 }
        val b = samples[after]
        if (b.timestampNs == timeNs) return doubleArrayOf(b.wx, b.wy, b.wz)
        val a = samples[after - 1]
        val f = (timeNs - a.timestampNs).toDouble() / (b.timestampNs - a.timestampNs)
        return doubleArrayOf(a.wx + f * (b.wx - a.wx), a.wy + f * (b.wy - a.wy), a.wz + f * (b.wz - a.wz))
    }

    /** H_rot = K R_{t->t+1} K^-1 with R_{t->t+1} = R_body^T. */
    fun rotationHomography(intrinsics: CameraIntrinsics, bodyRotation: Mat3): Mat3 =
        multiply(multiply(intrinsics.matrix(), transpose(bodyRotation)), intrinsics.inverseMatrix())

    /** Projects (x, y) through homography [h] and dehomogenises; null when the point maps to infinity. */
    fun project(h: Mat3, x: Double, y: Double): Pair<Double, Double>? {
        val w = h[6] * x + h[7] * y + h[8]
        if (!w.isFinite() || kotlin.math.abs(w) < 1e-12) return null
        val px = (h[0] * x + h[1] * y + h[2]) / w
        val py = (h[3] * x + h[4] * y + h[5]) / w
        return if (px.isFinite() && py.isFinite()) px to py else null
    }

    /** A camera rotation preserves the sign of ray depth. Rays turned behind the image plane have no image point. */
    fun projectCameraRay(h: Mat3, x: Double, y: Double): Pair<Double, Double>? =
        if (h[6] * x + h[7] * y + h[8] > 0) project(h, x, y) else null

    /** Inverse of a 3x3 matrix, or null when singular. */
    fun invert(m: Mat3): Mat3? {
        val c00 = m[4] * m[8] - m[5] * m[7]
        val c01 = m[5] * m[6] - m[3] * m[8]
        val c02 = m[3] * m[7] - m[4] * m[6]
        val det = m[0] * c00 + m[1] * c01 + m[2] * c02
        if (kotlin.math.abs(det) < 1e-12) return null
        val inv = 1.0 / det
        return doubleArrayOf(
            c00 * inv, (m[2] * m[7] - m[1] * m[8]) * inv, (m[1] * m[5] - m[2] * m[4]) * inv,
            c01 * inv, (m[0] * m[8] - m[2] * m[6]) * inv, (m[2] * m[3] - m[0] * m[5]) * inv,
            c02 * inv, (m[1] * m[6] - m[0] * m[7]) * inv, (m[0] * m[4] - m[1] * m[3]) * inv,
        )
    }
}
