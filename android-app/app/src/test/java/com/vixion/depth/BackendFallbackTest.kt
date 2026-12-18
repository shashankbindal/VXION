package com.vixion.depth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendFallbackTest {
    @Test fun firstWorkingBackendWinsAndNamesItself() {
        val tried = mutableListOf<DepthBackend>()
        val opened = BackendFallback.firstWorking(listOf(DepthBackend.XNNPACK, DepthBackend.CPU)) { backend ->
            tried += backend
            if (backend == DepthBackend.XNNPACK) error("xnn_create_resize_bilinear2d_nhwc_fp32 failed. Status:2") else "session"
        }
        assertEquals(listOf(DepthBackend.XNNPACK, DepthBackend.CPU), tried)
        assertEquals(DepthBackend.CPU, opened.backend)
        assertEquals("ONNX_CPU", opened.backend.wireName)
        assertEquals("session", opened.value)
        assertTrue(opened.failures.single().startsWith("ONNX_XNNPACK: xnn_create_resize"))
    }

    @Test fun anyExceptionTypeFallsBack() {
        val opened = BackendFallback.firstWorking(listOf(DepthBackend.XNNPACK, DepthBackend.CPU)) { backend ->
            if (backend == DepthBackend.XNNPACK) throw UnsupportedOperationException("EP not built") else 1
        }
        assertEquals(DepthBackend.CPU, opened.backend)
    }

    @Test fun stopsAtTheFirstSuccess() {
        var calls = 0
        BackendFallback.firstWorking(listOf(DepthBackend.CPU, DepthBackend.XNNPACK)) { calls++ }
        assertEquals(1, calls)
    }

    @Test(expected = IllegalStateException::class)
    fun allFailingThrowsWithEveryReason() {
        BackendFallback.firstWorking(listOf(DepthBackend.XNNPACK, DepthBackend.CPU)) { error("boom") }
    }
}
