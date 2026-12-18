package com.vixion.pipeline

import android.graphics.Bitmap
import android.os.Debug
import android.util.Log
import com.vixion.capture.EvidenceFrames
import com.vixion.capture.SweepOutcome
import com.vixion.capture.SweepTiming
import com.vixion.crypto.CaptureCheck
import com.vixion.crypto.CaptureDiagnostics
import com.vixion.crypto.Signals
import com.vixion.depth.DepthEstimator
import com.vixion.depth.DepthMap
import com.vixion.fusion.Assessment
import com.vixion.fusion.DepthEvidence
import com.vixion.fusion.FusionEngine
import com.vixion.fusion.GateCheck
import com.vixion.fusion.GateReport
import com.vixion.fusion.Verdict
import com.vixion.geometry.FlowVector
import com.vixion.geometry.Roi
import java.io.ByteArrayOutputStream

/** Numbers for the Judge Debug View. Real measurements only. */
data class DebugStats(
    val totalLatencyMs: Long,
    val depthInferenceMs: Long?,
    val measuredFps: Double,
    val frameCount: Int,
    val javaHeapMb: Long,
    val nativeHeapMb: Long,
    val borderResidualPx: Double?,
    val lateralTranslationPx: Double,
    val quadrantsCovered: Int,
)

/** Bitmaps are owned by this object: call [release] when the result screen is left. */
class DebugArtifacts(
    val keyframe: Bitmap,
    val heatmap: Bitmap?,
    val flow: List<FlowVector>,
    val roi: Roi,
    val stats: DebugStats,
) {
    fun release() {
        keyframe.recycle()
        heatmap?.recycle()
    }
}

/** The thresholds a score is read against, as configured when it was computed. */
data class ScoreBand(val tauLow: Double, val tauHigh: Double, val fusesDepth: Boolean)

class AssessmentResult(
    val assessment: Assessment,
    val signals: Signals,
    val keyframeJpeg: ByteArray,
    val debug: DebugArtifacts?,
    /** Every decision check with measured value vs threshold; empty for the accessible fallback. */
    val gates: List<GateCheck> = emptyList(),
    val timing: SweepTiming? = null,
    val measuredFps: Double? = null,
    /** Null for the accessible fallback (nothing was scored). */
    val band: ScoreBand? = null,
    /** Extra sharp frames from the slide, JPEG-encoded and within the size cap; empty for the accessible fallback. */
    val evidenceFrames: List<EvidenceJpeg> = emptyList(),
)

/** Turns a finished sweep into a verdict: quality gates, then (only if useDepth) the depth model, then fusion or the depth veto. Runs off the main thread. */
class AssessmentPipeline(private val depth: DepthEstimator, private val engine: FusionEngine) {

    /** [keepDebug] retains the keyframe and heatmap for the debug view; otherwise every bitmap is recycled here. */
    fun assess(sweep: SweepOutcome.Completed, keepDebug: Boolean): AssessmentResult {
        val startedNs = System.nanoTime()
        val geometry = sweep.geometry
        val evidence = geometry.evidence

        var depthMap: DepthMap? = null
        var depthEvidence: DepthEvidence? = null
        val failure = engine.checkQuality(evidence)
        val assessment = when {
            failure != null -> engine.abstain(failure)
            // Default geometry-only operating point: no ONNX inference at sweep time (latency / thermal).
            !engine.config.useDepth -> engine.decide(evidence, null)
            else -> {
                // The veto configuration lets depth only downgrade a pass, so the model runs only after geometry passed.
                val geometryVerdict = if (engine.config.fusesDepth) null else engine.decide(evidence, null)
                if (geometryVerdict != null && geometryVerdict.verdict != Verdict.CAPTURE_CHECKS_PASSED) {
                    geometryVerdict
                } else {
                    val map = depth.estimate(sweep.keyframe).also { depthMap = it }
                    val ai = DoubleArray(evidence.roiKeypoints) { i ->
                        map.sample(geometry.roiStart[2 * i], geometry.roiStart[2 * i + 1], sweep.keyframe.width, sweep.keyframe.height)
                    }
                    DepthEvidence.of(ai, geometry.roiParallaxPx).also { depthEvidence = it }.let { engine.decide(evidence, it) }
                }
            }
        }

        val jpeg = encodeJpeg(sweep.keyframe, JPEG_QUALITY)
        val evidenceFrames = sweep.evidence.mapNotNull { candidate ->
            EvidenceFrames.fit { encodeJpeg(candidate.frame, it) }?.let { EvidenceJpeg(it, candidate.offsetMs) }
        }
        sweep.evidence.forEach { it.frame.recycle() }
        val latencyMs = (System.nanoTime() - startedNs) / 1_000_000
        val gates = GateReport.build(engine.config, evidence, depthEvidence, assessment)
        val stoppingCheck = GateReport.firstFailure(gates)
        val signals = Signals(
            spearmanRho = Signals.round4(assessment.spearmanRho),
            roiHomographyResidual = Signals.round4(evidence.roiResidualPx),
            depthVariance = Signals.round4(depthEvidence?.depthVariance),
            roiKeypoints = evidence.roiKeypoints,
            inferenceBackend = depthMap?.backend ?: BACKEND_NONE, // NONE = the depth model was not run (useDepth off, a gate failed or geometry did not pass)
            latencyMs = latencyMs,
            captureDiagnostics = CaptureDiagnostics(
                assessmentReason = assessment.insufficientReason?.name,
                decidingCheck = stoppingCheck?.let { CaptureCheck(it.id.name, it.measured, it.required) },
                slideMs = sweep.timing.slideMs,
                observedHorizontalPx = Signals.round4(geometry.observedHorizontalPx),
                translationPx = Signals.round4(evidence.lateralTranslationPx),
                gyroRotationDeg = Signals.round4(geometry.rotationDeg),
                roiFitMethod = geometry.roiFitMethod,
                roiInliers = evidence.roiHomography?.inliers,
                residualLimitPx = engine.maxResidualPx(evidence.frameWidthPx, evidence.frameHeightPx),
                compensatedHorizontalPx = Signals.round4(geometry.compensatedHorizontalPx),
            ),
        )

        val debug = if (keepDebug) {
            DebugArtifacts(sweep.keyframe, depthMap?.toHeatmap(), geometry.flowVectors, sweep.roi, stats(sweep, depthMap, latencyMs))
        } else {
            sweep.keyframe.recycle()
            null
        }
        Log.i(
            TAG,
            "verdict=${assessment.verdict} reason=${assessment.insufficientReason} fps=%.1f frames=%d hold=%dms slide=%dms/%d frames backend=%s latency=%dms | %s".format(
                java.util.Locale.US, sweep.measuredFps, sweep.frameCount, sweep.timing.holdMs, sweep.timing.slideMs, sweep.timing.slideFrames,
                signals.inferenceBackend, latencyMs, GateReport.toLog(gates),
            ),
        )
        return AssessmentResult(
            assessment, signals, jpeg, debug, gates, sweep.timing, sweep.measuredFps,
            ScoreBand(engine.config.tauLow, engine.config.tauHigh, engine.config.fusesDepth),
            evidenceFrames,
        )
    }

    private fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    private fun stats(sweep: SweepOutcome.Completed, map: DepthMap?, latencyMs: Long): DebugStats {
        val runtime = Runtime.getRuntime()
        return DebugStats(
            totalLatencyMs = latencyMs,
            depthInferenceMs = map?.inferenceMs,
            measuredFps = sweep.measuredFps,
            frameCount = sweep.frameCount,
            javaHeapMb = (runtime.totalMemory() - runtime.freeMemory()) / BYTES_PER_MB,
            nativeHeapMb = Debug.getNativeHeapAllocatedSize() / BYTES_PER_MB,
            borderResidualPx = sweep.geometry.evidence.borderResidualPx,
            lateralTranslationPx = sweep.geometry.evidence.lateralTranslationPx,
            quadrantsCovered = sweep.geometry.evidence.quadrantsCovered,
        )
    }

    companion object {
        const val BACKEND_NONE = "NONE"
        private const val TAG = "VIXION"
        private const val JPEG_QUALITY = 90
        private const val BYTES_PER_MB = 1024 * 1024
    }
}
