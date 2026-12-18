package com.vixion.capture

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.vixion.fusion.FusionConfig
import com.vixion.fusion.FusionEngine
import com.vixion.geometry.AnalysisFrame
import com.vixion.geometry.CameraIntrinsics
import com.vixion.geometry.GeometryConfig
import com.vixion.geometry.GyroBuffer
import com.vixion.geometry.GyroMath
import com.vixion.geometry.GyroSample
import com.vixion.geometry.Roi
import com.vixion.geometry.SweepGeometry
import com.vixion.geometry.SweepTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

enum class SweepFailure { NO_STEADY_KEYFRAME, NO_LATERAL_MOTION, LOST_ITEM_TRACKING, ANALYSIS_FAILED, GYRO_UNAVAILABLE, CAMERA_UNAVAILABLE, UNSUPPORTED_FRAME_ASPECT }

/** Where a running sweep is: looking for a sharp steady keyframe, holding until the user slides, or timing the slide. */
enum class SweepStage { FINDING_KEYFRAME, WAITING_FOR_MOTION, SWEEPING }

/** Progress toward the horizontal movement target, plus the safety timer and original tracks still present. */
data class SweepStatus(
    val stage: SweepStage,
    val progress: Float,
    val remainingMs: Long,
    val canFinish: Boolean = false,
    val roiTracks: Int = 0,
)

/** How the sweep was timed, for the result screen and logcat. */
data class SweepTiming(
    /** Keyframe to first sideways motion: the user's hold time. */
    val holdMs: Long,
    /** First motion to the last tracked frame. */
    val slideMs: Long,
    /** Frames tracked during the slide (the frames the violation fraction is measured over). */
    val slideFrames: Int,
)

sealed interface SweepOutcome {
    /** [keyframe] and [evidence] are owned by the receiver, who must recycle them. */
    class Completed(
        val geometry: SweepGeometry,
        val keyframe: Bitmap,
        val frameCount: Int,
        val measuredFps: Double,
        val roi: Roi,
        val timing: SweepTiming,
        /** Sharp frames from later in the slide, owned like [keyframe]; offsets are measured from the keyframe. */
        val evidence: List<EvidenceCandidate<Bitmap>> = emptyList(),
    ) : SweepOutcome {
        /** Frees the bitmaps when the outcome is dropped instead of handed on (cancellation, failed assessment). */
        fun release() {
            keyframe.recycle()
            evidence.forEach { it.frame.recycle() }
        }
    }

    /** [detail] holds the measured values behind the failure, in plain words, when there are any. */
    data class Failed(val reason: SweepFailure, val detail: String? = null) : SweepOutcome
}

/**
 * Runs one guided sweep: waits for a sharp steady keyframe and starts tracking from it, waits for the user to start
 * sliding (gyro-compensated horizontal displacement reaches [CaptureConfig.motionStartFrac] of the frame width), then tracks for
 * the guided slide until the horizontal target, manual finish, or time cap ends it. The analysis stream, gyro and native buffers
 * are released before returning. The spike applies the same timing limits to recorded clips.
 */
class SweepRecorder(
    context: Context,
    private val camera: SweepCamera,
    private val config: CaptureConfig,
    private val geometryConfig: GeometryConfig,
    private val fusionConfig: FusionConfig,
) {
    private val gyroBuffer = GyroBuffer()
    private val gyroSensor = GyroSensor(context) { timestampNs, x, y, z ->
        val (cx, cy, cz) = GyroMath.deviceToCamera(x.toDouble(), y.toDouble(), z.toDouble())
        gyroBuffer.add(GyroSample(timestampNs, cx, cy, cz))
    }

    private val _coaching = MutableStateFlow(Coaching.GOOD)
    val coaching: StateFlow<Coaching> = _coaching.asStateFlow()

    private val finishRequested = AtomicBoolean()
    private val idle = SweepStatus(SweepStage.FINDING_KEYFRAME, 0f, config.maxSweepDurationMs)
    private val _status = MutableStateFlow(idle)
    val status: StateFlow<SweepStatus> = _status.asStateFlow()

    fun requestFinish() {
        if (_status.value.canFinish) finishRequested.set(true)
    }

    suspend fun record(): SweepOutcome {
        val facts = camera.facts() ?: return SweepOutcome.Failed(SweepFailure.CAMERA_UNAVAILABLE)
        if (!gyroSensor.start()) return SweepOutcome.Failed(SweepFailure.GYRO_UNAVAILABLE)
        finishRequested.set(false)
        _status.value = idle
        _coaching.value = Coaching.GOOD

        val analyzer = SweepAnalyzer(facts)
        try {
            return suspendCancellableCoroutine { continuation ->
                // A sweep that completes while the caller is being cancelled is never delivered: free its keyframe.
                analyzer.onFinished = { outcome ->
                    continuation.resume(outcome) { _, dropped, _ -> (dropped as? SweepOutcome.Completed)?.release() }
                }
                camera.startAnalysis(analyzer)
            }
        } finally {
            // Resource rule: stop the 60 fps stream and the gyro the instant the sweep ends or is cancelled.
            camera.stopAnalysis()
            gyroSensor.stop()
            analyzer.close() // waits for an in-flight frame; safe even after the analysis executor was shut down
            gyroBuffer.clear()
            _coaching.value = Coaching.GOOD
            _status.value = idle
        }
    }

    /** [analyze] (analysis thread) and [close] (caller's thread) are serialised on this object's monitor. */
    private inner class SweepAnalyzer(private val facts: CameraFacts) : ImageAnalysis.Analyzer, AutoCloseable {
        var onFinished: (SweepOutcome) -> Unit = {}

        private val gray = Mat()
        private val resized = Mat()
        private val laplacian = Mat()
        private var tracker: SweepTracker? = null
        private var roi: Roi? = null
        private var keyframe: Bitmap? = null

        private var finished = false
        private var closed = false
        private var firstFrameNs = 0L
        private var previousFrameNs = 0L
        private var sweepStartNs = 0L // keyframe
        private var motionStartNs = 0L // first frame past the motion trigger
        private var frames = 0
        private var slideFrames = 0
        private var violations = 0
        private var bestKeyframeTracks: IntArray? = null
        private var originalRoiTracks = 0
        // Last measured live values, reported when the keyframe search times out.
        private var lastAngularSpeed = 0.0
        private var bestBlur = 0.0
        private val evidence = EvidenceSelector<Bitmap>(config.minLaplacianVariance) { it.recycle() }

        @Synchronized
        override fun analyze(image: ImageProxy) {
            try {
                if (!finished && !closed) process(image)
            } catch (e: Exception) {
                Log.e(TAG, "Sweep analysis failed", e)
                if (!finished) finish(SweepOutcome.Failed(SweepFailure.ANALYSIS_FAILED, e.message ?: e.javaClass.simpleName))
            } finally {
                image.close()
            }
        }

        private fun process(image: ImageProxy) {
            val timestampNs = image.imageInfo.timestamp
            val plane = image.planes[0]
            val rgba = Mat(image.height, image.width, CvType.CV_8UC4, plane.buffer, plane.rowStride.toLong())
            try {
                if (image.width > image.height || !AnalysisFrame.hasAnalysisAspect(image.width, image.height)) {
                    // A cropped (non-4:3) stream sees a different field of view than calibration: refuse, don't guess.
                    return finish(SweepOutcome.Failed(SweepFailure.UNSUPPORTED_FRAME_ASPECT))
                }
                val frame = toAnalysisFrame(rgba)
                Imgproc.cvtColor(frame, gray, Imgproc.COLOR_RGBA2GRAY)
                val activeTracker = tracker ?: createTracker()
                val activeRoi = checkNotNull(roi)
                if (firstFrameNs == 0L) firstFrameNs = timestampNs

                val angularSpeed = angularSpeed(timestampNs)
                val blur = laplacianVariance(activeRoi)
                val luma = meanLuma(activeRoi)

                if (sweepStartNs == 0L) {
                    val coaching = CoachingGate.evaluate(GateInput(angularSpeed, null, blur, luma), config)
                    _coaching.value = coaching
                    if (previousFrameNs != 0L) lastAngularSpeed = angularSpeed
                    bestBlur = maxOf(bestBlur, blur)
                    when {
                        // The first frame has no previous interval, so its steadiness is unknown: never the keyframe.
                        // Binding the analysis stream restarts the camera session: AE/AF/OIS settle for a moment and the
                        // image drifts while the phone is still, so no keyframe is taken during the warm-up.
                        timestampNs - firstFrameNs > config.keyframeTimeoutMs * NS_PER_MS -> finish(
                            bestKeyframeTracks?.let(::trackingFailure) ?: SweepOutcome.Failed(
                                SweepFailure.NO_STEADY_KEYFRAME,
                                "sharpest frame %.0f (need >= %.0f); last turn rate %.2f rad/s (need <= %.2f)".format(
                                    java.util.Locale.US, bestBlur, config.minLaplacianVariance, lastAngularSpeed, config.maxAngularSpeedRadPerS,
                                ),
                            ),
                        )
                        coaching == Coaching.GOOD && previousFrameNs != 0L &&
                            timestampNs - firstFrameNs >= config.keyframeWarmupMs * NS_PER_MS -> beginSweep(frame, activeTracker, timestampNs)
                    }
                } else {
                    val flow = activeTracker.track(gray, timestampNs)
                    val counts = activeTracker.roiQuadrantCounts()
                    if (!trackingViable(counts)) return finish(trackingFailure(counts))
                    val displacement = activeTracker.horizontalRoiDisplacementPx(compensateRotation = true)
                    val targetPx = config.slideTargetFrac * AnalysisFrame.WIDTH_PX
                    val progress = if (displacement.isFinite()) (displacement / targetPx).coerceIn(0.0, 1.0) else 0.0
                    val sliding = motionStartNs != 0L
                    val pace = SlidePace(
                        if (sliding) SweepStage.SWEEPING else SweepStage.WAITING_FOR_MOTION,
                        (timestampNs - if (sliding) motionStartNs else sweepStartNs) / NS_PER_MS,
                        progress,
                    )
                    val trackMargin = counts.sum().toDouble() / fusionConfig.minRoiKeypoints
                    val coaching = CoachingGate.evaluate(GateInput(
                        angularSpeed, flow?.div(activeRoi.width), blur, luma, trackMargin,
                        Math.toDegrees(activeTracker.accumulatedRotationRad()), pace,
                    ), config)
                    _coaching.value = coaching
                    frames++
                    if (motionStartNs == 0L) {
                        if (displacement >= config.motionStartFrac * AnalysisFrame.WIDTH_PX) {
                            motionStartNs = timestampNs
                            Log.d(TAG, "motion start after %d ms hold (%.1f px)".format(java.util.Locale.US, (timestampNs - sweepStartNs) / NS_PER_MS, displacement))
                        } else if (timestampNs - sweepStartNs > config.motionStartTimeoutMs * NS_PER_MS) {
                            return finish(
                                SweepOutcome.Failed(
                                    SweepFailure.NO_LATERAL_MOTION,
                                    "moved %.1f px of %.1f px needed in %.1f s; %d box keypoints tracked".format(
                                        java.util.Locale.US, displacement, config.motionStartFrac * AnalysisFrame.WIDTH_PX,
                                        config.motionStartTimeoutMs / 1000.0, activeTracker.roiTrackedCount,
                                    ),
                                ),
                            )
                        } else {
                            _status.value = SweepStatus(SweepStage.WAITING_FOR_MOTION, 0f, config.maxSweepDurationMs)
                        }
                    }
                    if (motionStartNs != 0L) {
                        slideFrames++
                        evidence.offer(progress, blur, (timestampNs - sweepStartNs) / NS_PER_MS) { toBitmap(frame) }
                        if (CoachingGate.countsAsViolation(coaching)) violations++
                        val elapsedMs = (timestampNs - motionStartNs) / NS_PER_MS
                        val manual = finishRequested.get()
                        val targetReached = displacement >= targetPx
                        if (config.shouldFinishSlide(elapsedMs, manual, targetReached)) {
                            val end = when {
                                manual -> "manual finish"
                                targetReached -> "movement target"
                                else -> "time cap"
                            }
                            Log.i(TAG, "slide ended: %s, %.1f px compensated horizontal, tracks %d/%d, gyro %.1f deg".format(
                                java.util.Locale.US, end, displacement, counts.sum(), originalRoiTracks,
                                Math.toDegrees(activeTracker.accumulatedRotationRad()),
                            ))
                            complete(activeTracker, activeRoi, timestampNs)
                        } else {
                            _status.value = SweepStatus(
                                SweepStage.SWEEPING,
                                progress.toFloat(),
                                config.maxSweepDurationMs - elapsedMs,
                                config.canFinishSlide(elapsedMs, progress),
                                counts.sum(),
                            )
                        }
                    }
                }
                previousFrameNs = timestampNs
            } finally {
                rgba.release()
            }
        }

        /** The delivered frame area-resampled to exactly [AnalysisFrame] (no-op when CameraX already delivers it). */
        private fun toAnalysisFrame(rgba: Mat): Mat {
            if (rgba.cols() == AnalysisFrame.WIDTH_PX && rgba.rows() == AnalysisFrame.HEIGHT_PX) return rgba
            Imgproc.resize(rgba, resized, Size(AnalysisFrame.WIDTH_PX.toDouble(), AnalysisFrame.HEIGHT_PX.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            return resized
        }

        private fun createTracker(): SweepTracker {
            val width = AnalysisFrame.WIDTH_PX
            val height = AnalysisFrame.HEIGHT_PX
            val region = Roi.centered(width, height, geometryConfig.roiFraction)
            val intrinsics = CameraIntrinsics.fromPhysical(facts.focalLengthMm, facts.sensorLongSideMm, width, height)
            roi = region
            return SweepTracker(intrinsics, region, gyroBuffer, geometryConfig, FusionEngine(fusionConfig)).also { tracker = it }
        }

        private fun trackingViable(counts: IntArray): Boolean =
            counts.sum() >= fusionConfig.minRoiKeypoints &&
                counts.count { it >= fusionConfig.minPointsPerQuadrant } >= fusionConfig.minQuadrantsCovered

        private fun trackingFailure(counts: IntArray): SweepOutcome.Failed {
            val covered = counts.count { it >= fusionConfig.minPointsPerQuadrant }
            val tracks = if (originalRoiTracks > 0) "%d of %d".format(counts.sum(), originalRoiTracks) else counts.sum().toString()
            return SweepOutcome.Failed(
                SweepFailure.LOST_ITEM_TRACKING,
                "%s tracks (need %d); %d/4 quadrants with at least %d tracks each".format(
                    tracks, fusionConfig.minRoiKeypoints, covered, fusionConfig.minPointsPerQuadrant,
                ),
            )
        }

        private fun beginSweep(rgba: Mat, activeTracker: SweepTracker, timestampNs: Long) {
            activeTracker.start(gray, timestampNs)
            val counts = activeTracker.roiQuadrantCounts()
            if (!trackingViable(counts)) {
                if (counts.sum() >= (bestKeyframeTracks?.sum() ?: 0)) bestKeyframeTracks = counts
                return
            }
            originalRoiTracks = counts.sum()
            keyframe = toBitmap(rgba)
            sweepStartNs = timestampNs
            _status.value = SweepStatus(SweepStage.WAITING_FOR_MOTION, 0f, config.maxSweepDurationMs)
            Log.d(TAG, "keyframe: %d ROI + border keypoints, sharpness %.0f".format(java.util.Locale.US, activeTracker.trackedCount, bestBlur))
        }

        private fun toBitmap(rgba: Mat): Bitmap =
            Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888).also { Utils.matToBitmap(rgba, it) }

        private fun complete(activeTracker: SweepTracker, activeRoi: Roi, timestampNs: Long) {
            val violationFraction = if (slideFrames == 0) 1.0 else violations.toDouble() / slideFrames
            val geometry = activeTracker.finish(facts.timestampsRealtime, violationFraction)
            val bitmap = checkNotNull(keyframe)
            keyframe = null
            val elapsedNs = timestampNs - sweepStartNs
            val timing = SweepTiming((motionStartNs - sweepStartNs) / NS_PER_MS, (timestampNs - motionStartNs) / NS_PER_MS, slideFrames)
            Log.d(TAG, "sweep done: %d frames in %d ms (hold %d ms, slide %d ms / %d frames), violations %d".format(
                java.util.Locale.US, frames, elapsedNs / NS_PER_MS, timing.holdMs, timing.slideMs, slideFrames, violations,
            ))
            finish(SweepOutcome.Completed(geometry, bitmap, frames, frames / (elapsedNs * 1e-9), activeRoi, timing, evidence.take()))
        }

        private fun finish(outcome: SweepOutcome) {
            if (outcome is SweepOutcome.Failed) Log.d(TAG, "sweep failed: ${outcome.reason} ${outcome.detail.orEmpty()}")
            finished = true
            onFinished(outcome)
        }

        /** Mean angular speed (rad/s) of the gyro over the last frame interval. */
        private fun angularSpeed(timestampNs: Long): Double {
            if (previousFrameNs == 0L) return 0.0
            val dt = (timestampNs - previousFrameNs) * 1e-9
            return if (dt <= 0) 0.0 else GyroMath.angle(gyroBuffer.rotationBetween(previousFrameNs, timestampNs)) / dt
        }

        private fun meanLuma(activeRoi: Roi): Double {
            val region = gray.submat(activeRoi.top, activeRoi.bottom, activeRoi.left, activeRoi.right)
            val mean = org.opencv.core.Core.mean(region).`val`[0]
            region.release()
            return mean
        }

        private fun laplacianVariance(activeRoi: Roi): Double {
            val region = gray.submat(activeRoi.top, activeRoi.bottom, activeRoi.left, activeRoi.right)
            Imgproc.Laplacian(region, laplacian, CvType.CV_16S)
            val mean = MatOfDouble()
            val std = MatOfDouble()
            org.opencv.core.Core.meanStdDev(laplacian, mean, std)
            val sigma = std.toArray()[0]
            region.release(); mean.release(); std.release()
            return sigma * sigma
        }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            tracker?.close()
            evidence.clear()
            keyframe?.recycle()
            keyframe = null
            gray.release()
            resized.release()
            laplacian.release()
        }
    }

    private companion object {
        const val TAG = "VIXION"
        const val NS_PER_MS = 1_000_000L
    }
}
