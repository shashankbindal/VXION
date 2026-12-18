package com.vixion.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class GyroMathTest {
    private val k = CameraIntrinsics(fx = 500.0, fy = 500.0, cx = 240.0, cy = 320.0)

    private fun assertMatrix(expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-9) =
        expected.indices.forEach { assertEquals("element $it", expected[it], actual[it], eps) }

    @Test fun zeroVectorIsIdentity() = assertMatrix(GyroMath.IDENTITY, GyroMath.rotationFromVector(0.0, 0.0, 0.0))

    @Test fun quarterTurnAboutZ() {
        val r = GyroMath.rotationFromVector(0.0, 0.0, PI / 2)
        assertMatrix(doubleArrayOf(0.0, -1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0), r)
        assertEquals(PI / 2, GyroMath.angle(r), 1e-9)
    }

    @Test fun rotationTimesTransposeIsIdentity() {
        val r = GyroMath.rotationFromVector(0.3, -0.2, 0.5)
        assertMatrix(GyroMath.IDENTITY, GyroMath.multiply(r, GyroMath.transpose(r)))
    }

    @Test fun constantRateIntegratesToRateTimesDuration() {
        val samples = (0..100).map { GyroSample(it * 10_000_000L, 0.0, 1.5, 0.0) } // 1.5 rad/s for 1 s
        val r = GyroMath.integrate(samples, 0, 1_000_000_000L)
        assertEquals(1.5, GyroMath.angle(r), 1e-9)
        assertMatrix(GyroMath.rotationFromVector(0.0, 1.5, 0.0), r, 1e-9)
    }

    @Test fun integrationClipsToRequestedWindow() {
        val samples = (0..100).map { GyroSample(it * 10_000_000L, 2.0, 0.0, 0.0) }
        val r = GyroMath.integrate(samples, 250_000_000L, 750_000_000L)
        assertEquals(1.0, GyroMath.angle(r), 1e-9)
    }

    @Test fun linearRampIsInterpolated() {
        val samples = listOf(GyroSample(0, 0.0, 0.0, 0.0), GyroSample(1_000_000_000L, 0.0, 0.0, 2.0)) // mean rate 1 rad/s
        assertEquals(1.0, GyroMath.angle(GyroMath.integrate(samples, 0, 1_000_000_000L)), 1e-9)
    }

    @Test fun timeOutsideTheSamplesHoldsTheNearestRate() {
        // Samples cover 0.2-0.4 s at 1 rad/s; the window 0-1 s extends past both ends, which hold that rate (np.interp).
        val samples = listOf(GyroSample(200_000_000L, 1.0, 0.0, 0.0), GyroSample(400_000_000L, 1.0, 0.0, 0.0))
        assertEquals(1.0, GyroMath.angle(GyroMath.integrate(samples, 0, 1_000_000_000L)), 1e-9)
        assertEquals(0.1, GyroMath.angle(GyroMath.integrate(samples, 500_000_000L, 600_000_000L)), 1e-9)
    }

    @Test fun emptyWindowOrNoSamplesGiveIdentity() {
        assertMatrix(GyroMath.IDENTITY, GyroMath.integrate(emptyList(), 0, 100))
        assertMatrix(GyroMath.IDENTITY, GyroMath.integrate(listOf(GyroSample(0, 1.0, 0.0, 0.0)), 100, 100))
    }

    @Test fun deviceToCameraFlipsYAndZ() {
        assertEquals(Triple(1.0, -2.0, -3.0), GyroMath.deviceToCamera(1.0, 2.0, 3.0))
    }

    @Test fun intrinsicsInverseUndoesMatrix() =
        assertMatrix(GyroMath.IDENTITY, GyroMath.multiply(k.matrix(), k.inverseMatrix()))

    @Test fun identityRotationGivesIdentityHomography() =
        assertMatrix(GyroMath.IDENTITY, GyroMath.rotationHomography(k, GyroMath.IDENTITY))

    @Test fun cameraYawRightShiftsStaticPointsLeft() {
        // Camera rotates +0.1 rad about its y axis (looks right): a static point at the principal point moves left.
        val h = GyroMath.rotationHomography(k, GyroMath.rotationFromVector(0.0, 0.1, 0.0))
        val moved = GyroMath.project(h, k.cx, k.cy)!!
        assertEquals(k.cx - k.fx * kotlin.math.tan(0.1), moved.first, 1e-6)
        assertEquals(k.cy, moved.second, 1e-6)
    }

    @Test fun projectAtInfinityIsNull() =
        assertNull(GyroMath.project(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0), 1.0, 1.0))

    @Test fun rotatingARayBehindTheCameraDoesNotProduceAnImagePoint() {
        val h = GyroMath.rotationHomography(k, GyroMath.rotationFromVector(0.0, Math.PI, 0.0))
        assertNull(GyroMath.projectCameraRay(h, k.cx, k.cy))
    }

    @Test fun invertRoundTrips() {
        val m = doubleArrayOf(2.0, 1.0, 0.0, 0.0, 3.0, 1.0, 1.0, 0.0, 1.0)
        assertMatrix(GyroMath.IDENTITY, GyroMath.multiply(m, GyroMath.invert(m)!!))
        assertNull(GyroMath.invert(DoubleArray(9)))
    }

    @Test fun bufferRotationBetweenMatchesIntegrate() {
        val buffer = GyroBuffer()
        (0..50).forEach { buffer.add(GyroSample(it * 20_000_000L, 0.0, 0.0, 1.0)) }
        assertEquals(0.5, GyroMath.angle(buffer.rotationBetween(0, 500_000_000L)), 1e-9)
        buffer.clear()
        assertTrue(GyroMath.angle(buffer.rotationBetween(0, 500_000_000L)) == 0.0)
    }
}
