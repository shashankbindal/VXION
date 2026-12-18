package com.vixion.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResidualsTest {
    private val src = doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0, 10.0)

    @Test fun exactHomographyHasZeroResidual() {
        val translate = doubleArrayOf(1.0, 0.0, 5.0, 0.0, 1.0, -3.0, 0.0, 0.0, 1.0)
        val dst = DoubleArray(8) { if (it % 2 == 0) src[it] + 5 else src[it] - 3 }
        assertEquals(0.0, Residuals.symmetricTransfer(translate, src, dst)!!, 1e-9)
    }

    @Test fun offPlanePointRaisesResidual() {
        val identity = GyroMath.IDENTITY
        val dst = src.copyOf().also { it[0] += 4.0 } // one point displaced 4 px, others static
        // forward error 4 and backward error 4 for that point, 0 for the rest: mean over 4 points = 1
        assertEquals(1.0, Residuals.symmetricTransfer(identity, src, dst)!!, 1e-9)
    }

    @Test fun singularHomographyIsRejected() = assertNull(Residuals.symmetricTransfer(DoubleArray(9), src, src))

    @Test fun medianHandlesOddEvenAndEmpty() {
        assertEquals(2.0, Residuals.median(doubleArrayOf(3.0, 1.0, 2.0)), 0.0)
        assertEquals(2.5, Residuals.median(doubleArrayOf(4.0, 1.0, 2.0, 3.0)), 0.0)
        assertEquals(0.0, Residuals.median(doubleArrayOf()), 0.0)
    }

    @Test fun roiQuadrantsAreRowMajor() {
        val roi = Roi.centered(480, 640, 0.5) // the spike's normalised box (0.25, 0.25, 0.5, 0.5)
        assertEquals(Roi(120, 160, 360, 480), roi)
        assertEquals(0, roi.quadrant(130.0, 170.0))
        assertEquals(1, roi.quadrant(350.0, 170.0))
        assertEquals(2, roi.quadrant(130.0, 470.0))
        assertEquals(3, roi.quadrant(350.0, 470.0))
    }

    @Test fun cameraIntrinsicsFromPhysicalOptics() {
        val k = CameraIntrinsics.fromPhysical(focalLengthMm = 5.0, sensorLongSideMm = 6.4, widthPx = 480, heightPx = 640)
        assertEquals(5.0 / 6.4 * 640, k.fx, 1e-9)
        assertEquals(240.0, k.cx, 0.0)
        assertEquals(320.0, k.cy, 0.0)
    }
}
