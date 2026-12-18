package com.vixion.depth

import org.junit.Assert.assertEquals
import org.junit.Test

class DepthPreprocessorTest {
    @Test fun portraitFrameKeepsAspectOnPatchGrid() {
        val (w, h) = DepthPreprocessor.inputSize(480, 640)
        assertEquals(252, w)
        assertEquals(336, h)
    }

    @Test fun sizesAreAlwaysPatchMultiples() {
        for ((fw, fh) in listOf(480 to 640, 720 to 1280, 641 to 479, 100 to 100)) {
            val (w, h) = DepthPreprocessor.inputSize(fw, fh)
            assertEquals(0, w % DepthPreprocessor.PATCH)
            assertEquals(0, h % DepthPreprocessor.PATCH)
        }
    }

    @Test fun chwLayoutAndImageNetNormalisation() {
        val red = byteArrayOf(0xFF.toByte(), 0, 0, 0xFF.toByte())
        val out = DepthPreprocessor.toChw(red + red, width = 2, height = 1)
        assertEquals((1f - 0.485f) / 0.229f, out[0], 1e-5f) // R plane
        assertEquals((0f - 0.456f) / 0.224f, out[2], 1e-5f) // G plane starts after 2 pixels
        assertEquals((0f - 0.406f) / 0.225f, out[4], 1e-5f) // B plane
        assertEquals(6, out.size)
    }

    /** Expected values from numpy: vixion_spike.depth.normalize_depth on the same arrays. */
    @Test fun normaliseMatchesSpikePercentileScaling() {
        val ramp = FloatArray(101) { it.toFloat() } // p2 = 2, p98 = 98, median 50: (v - 2) / 96
        val out = DepthPreprocessor.normalise(ramp)
        assertEquals(-2f / 96f, out[0], 1e-6f)
        assertEquals(48f / 96f, out[50], 1e-6f)
        assertEquals(98f / 96f, out[100], 1e-6f)
        // Near-flat map: range 0.004 is below 0.25 * |median| = 0.25, so the floor stops it being stretched.
        val flat = floatArrayOf(1.000f, 1.001f, 1.002f, 1.003f, 1.004f)
        assertEquals(0.004f / 0.25f, DepthPreprocessor.normalise(flat)[4] - DepthPreprocessor.normalise(flat)[0], 1e-4f)
    }

    @Test fun percentileInterpolatesLikeNumpy() {
        val sorted = floatArrayOf(1f, 2f, 4f, 8f) // np.percentile([1,2,4,8], [2, 50, 98]) = [1.06, 3.0, 7.76]
        assertEquals(1.06, DepthPreprocessor.percentile(sorted, 2.0), 1e-6)
        assertEquals(3.0, DepthPreprocessor.percentile(sorted, 50.0), 1e-6)
        assertEquals(7.76, DepthPreprocessor.percentile(sorted, 98.0), 1e-6)
    }

    @Test fun bilinearSampleUsesPixelCentresAndClampsAtEdges() {
        val map = DepthMap(floatArrayOf(0f, 1f, 2f, 3f), width = 2, height = 2, backend = "TEST", inferenceMs = 0)
        // 4x4 frame onto a 2x2 map: frame pixel (1.5, 1.5) is the map's centre -> mean of all four values.
        assertEquals(1.5, map.sample(1.5, 1.5, 4, 4), 1e-9)
        assertEquals(0.0, map.sample(0.0, 0.0, 4, 4), 1e-9) // clamped to the corner value
        assertEquals(3.0, map.sample(3.9, 3.9, 4, 4), 1e-9)
    }
}
