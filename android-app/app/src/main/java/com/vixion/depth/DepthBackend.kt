package com.vixion.depth

/** ONNX Runtime execution providers the depth model can be opened on. [wireName] is the signed `inference_backend`. */
enum class DepthBackend(val wireName: String) {
    /**
     * Opt-in only. On a Moto G86 Power (Android 15) the XNNPACK EP is accepted when registered but session creation then
     * throws in `xnn_create_resize_bilinear2d_nhwc_fp32` (Status 2): Depth Anything V2 has five `Resize` ops with
     * `mode=linear, coordinate_transformation_mode=align_corners` that XNNPACK claims but cannot build.
     */
    XNNPACK("ONNX_XNNPACK"),
    CPU("ONNX_CPU"),
}

/** Pure ordered fallback, so the policy is unit-testable without ONNX Runtime. */
object BackendFallback {
    class Opened<T>(val backend: DepthBackend, val value: T, val failures: List<String>)

    /**
     * Returns the first candidate that [open] (session creation plus a warm-up inference) completes on. Any exception
     * moves on to the next candidate, so a provider that fails at registration, at session init or at first run never
     * blocks the model; the result names the backend that actually ran. Throws, listing every failure, if none works.
     */
    fun <T> firstWorking(candidates: List<DepthBackend>, open: (DepthBackend) -> T): Opened<T> {
        require(candidates.isNotEmpty()) { "no depth backend to try" }
        val failures = mutableListOf<String>()
        for (backend in candidates) {
            try {
                return Opened(backend, open(backend), failures.toList())
            } catch (e: Exception) {
                failures += "${backend.wireName}: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        throw IllegalStateException("depth model could not run on any backend (${failures.joinToString("; ")})")
    }
}
