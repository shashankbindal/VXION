package com.vixion.ui

import android.app.Application
import android.content.Context
import androidx.camera.view.PreviewView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import android.util.Log
import com.vixion.BuildConfig
import com.vixion.R
import com.vixion.VixionApp
import com.vixion.capture.Coaching
import com.vixion.capture.SweepCamera
import com.vixion.capture.SweepFailure
import com.vixion.capture.SweepOutcome
import com.vixion.capture.SweepRecorder
import com.vixion.capture.SweepStatus
import com.vixion.crypto.AttestedSigner
import com.vixion.crypto.Signals
import com.vixion.depth.DepthStatus
import com.vixion.depth.allowsSweep
import com.vixion.fusion.Assessment
import com.vixion.fusion.FusionEngine
import com.vixion.fusion.Verdict
import com.vixion.net.ApiException
import com.vixion.net.VixionApi
import com.vixion.pipeline.AssessmentPipeline
import com.vixion.pipeline.AssessmentResult
import com.vixion.pipeline.CaptureLabel
import com.vixion.pipeline.ClaimAttempt
import com.vixion.pipeline.ClaimIds
import com.vixion.pipeline.ClaimPayload
import com.vixion.pipeline.ClaimSubmitter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

class VixionViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VixionApp
    private val prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val camera = SweepCamera(application, app.captureConfig)
    private val recorder = SweepRecorder(application, camera, app.captureConfig, app.geometryConfig, app.fusionConfig)
    private val pipeline = AssessmentPipeline(app.depthEstimator, FusionEngine(app.fusionConfig))
    private val submitter = ClaimSubmitter(VixionApi { _state.value.baseUrl }, AttestedSigner())

    private val _state = MutableStateFlow(
        UiState(
            baseUrl = prefs.getString(KEY_BASE_URL, null) ?: BuildConfig.DEFAULT_BASE_URL,
            developerMode = prefs.getBoolean(KEY_DEVELOPER, false),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    val coaching: StateFlow<Coaching> = recorder.coaching
    val sweepStatus: StateFlow<SweepStatus> = recorder.status
    val maxSweepDurationMs: Long = app.captureConfig.maxSweepDurationMs
    val depthStatus: StateFlow<DepthStatus> =
        if (app.fusionConfig.useDepth) app.depthEstimator.status else MutableStateFlow(DepthStatus.Off)
    val roiFraction: Double = app.geometryConfig.roiFraction

    private var job: Job? = null

    /** Binds preview + still capture; independent of the depth model, so the preview runs even if the model failed. */
    suspend fun bindCamera(owner: LifecycleOwner, previewView: PreviewView) {
        try {
            camera.bind(owner, previewView)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            notify(Notice(R.string.failure_camera_bind, e.message ?: e.javaClass.simpleName))
        }
    }

    /** Labels are developer tooling: only a debug build in developer mode may put one into the signed telemetry. */
    val labelsAvailable: Boolean get() = BuildConfig.DEBUG && _state.value.developerMode

    /** Fixes the claim for the next capture: a fresh id per attempt (the verifier binds each nonce to a claim id). */
    private fun newAttempt(): ClaimAttempt? {
        val current = _state.value
        val id = ClaimIds.forNextSweep(current.developerMode, current.claimIdOverride) ?: run {
            notify(Notice(R.string.failure_claim_id, current.claimIdOverride))
            return null
        }
        return ClaimAttempt(id, current.captureLabel.takeIf { labelsAvailable })
    }

    fun startSweep() {
        if (_state.value.phase != Phase.IDLE || !depthStatus.value.allowsSweep) return
        if (!app.openCvReady) return notify(Notice(R.string.failure_generic, "OpenCV native library failed to load"))
        val attempt = newAttempt() ?: return
        Log.d(TAG, "sweep attempt: claim ${attempt.claimId} label ${attempt.captureLabel?.wireName ?: "none"}")
        job = viewModelScope.launch {
            update { copy(phase = Phase.SWEEPING, notice = null, attempt = attempt, claimIdOverride = "") }
            val outcome = try {
                recorder.record()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Sweep could not start", e)
                SweepOutcome.Failed(SweepFailure.ANALYSIS_FAILED, e.message ?: e.javaClass.simpleName)
            }
            when (outcome) {
                is SweepOutcome.Failed -> update { copy(phase = Phase.IDLE, notice = outcome.toNotice()) }
                is SweepOutcome.Completed -> analyze(outcome)
            }
        }
    }

    fun finishSweep() = recorder.requestFinish()

    private suspend fun analyze(sweep: SweepOutcome.Completed) {
        update { copy(phase = Phase.ANALYZING) }
        var result: AssessmentResult? = null
        try {
            val keepDebug = _state.value.debugEnabled
            // Assigned inside the block so a result finished just as the job is cancelled is still released below.
            withContext(Dispatchers.Default) { result = pipeline.assess(sweep, keepDebug) }
            showResult(checkNotNull(result))
        } catch (e: Exception) {
            // Cancelled or failed: nothing will show these bitmaps (recycling twice is a no-op).
            result?.debug?.release()
            sweep.release()
            if (e is CancellationException) throw e
            update { copy(phase = Phase.IDLE, notice = Notice(R.string.failure_generic, e.message ?: e.javaClass.simpleName)) }
        }
    }

    /** One-tap alternative for people who cannot perform the sweep: a still frame signed with ACCESSIBLE_FALLBACK. */
    fun useAccessibleFallback() {
        if (_state.value.phase != Phase.IDLE) return
        val attempt = newAttempt() ?: return
        job = viewModelScope.launch {
            update { copy(phase = Phase.ANALYZING, notice = null, attempt = attempt.copy(captureLabel = null), claimIdOverride = "") }
            try {
                val startedNs = System.nanoTime()
                val jpeg = camera.captureStill()
                val signals = Signals(null, null, null, 0, AssessmentPipeline.BACKEND_NONE, (System.nanoTime() - startedNs) / 1_000_000)
                showResult(AssessmentResult(Assessment(Verdict.ACCESSIBLE_FALLBACK, null, null, null), signals, jpeg, null))
            } catch (e: Exception) {
                update { copy(phase = Phase.IDLE, notice = Notice(R.string.failure_generic, e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    fun submit() {
        val current = _state.value
        if (current.submit == SubmitState.InFlight) return
        val result = current.result ?: return
        val attempt = current.attempt ?: return
        val orderValue = current.orderValue.toIntOrNull() ?: return update { copy(submit = SubmitState.Failed("order value must be a whole number")) }
        update { copy(submit = SubmitState.InFlight) }
        viewModelScope.launch {
            val next = try {
                val payload = ClaimPayload(result.assessment.verdict.wireName, result.signals, result.keyframeJpeg, attempt.captureLabel, result.evidenceFrames)
                val outcome = submitter.submit(attempt.claimId, orderValue, payload)
                val record = if (outcome.accepted) parseClaimRecord(outcome.body) else null
                SubmitState.Done(
                    outcome.httpStatus, outcome.body.take(BODY_PREVIEW_LIMIT),
                    (record?.get("claim_id") as? JsonPrimitive)?.content,
                    (record?.get("verified") as? JsonPrimitive)?.booleanOrNull,
                )
            } catch (e: ApiException) {
                SubmitState.Failed(e.message.orEmpty())
            } catch (e: Exception) {
                SubmitState.Failed(e.message ?: e.javaClass.simpleName)
            }
            update { copy(submit = next) }
        }
    }

    fun newCapture() {
        if (_state.value.submit == SubmitState.InFlight) return
        _state.value.result?.debug?.release()
        update { copy(screen = Screen.CAPTURE, phase = Phase.IDLE, result = null, attempt = null, submit = SubmitState.Idle, notice = null) }
    }

    fun openCredits() = update { copy(screen = Screen.CREDITS) }
    fun closeCredits() = update { copy(screen = if (result != null) Screen.RESULT else Screen.CAPTURE) }
    fun setDeveloperMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEVELOPER, enabled).apply()
        update { copy(developerMode = enabled) }
    }

    fun openRecorder() = update { copy(screen = Screen.RECORDER) }
    fun closeRecorder() = update { copy(screen = Screen.CAPTURE) }
    fun setDebugEnabled(enabled: Boolean) = update { copy(debugEnabled = enabled) }
    fun setClaimIdOverride(value: String) = update { copy(claimIdOverride = value.trim()) }
    fun setCaptureLabel(value: CaptureLabel) = update { copy(captureLabel = value) }
    fun setOrderValue(value: String) = update { copy(orderValue = value.filter(Char::isDigit)) }
    fun setBaseUrl(value: String) {
        prefs.edit().putString(KEY_BASE_URL, value).apply()
        update { copy(baseUrl = value) }
    }

    override fun onCleared() {
        job?.cancel()
        _state.value.result?.debug?.release()
        camera.release()
    }

    private fun parseClaimRecord(body: String): JsonObject? = runCatching {
        Json.parseToJsonElement(body) as? JsonObject
    }.getOrNull()

    private fun showResult(result: AssessmentResult) = update { copy(phase = Phase.IDLE, result = result, screen = Screen.RESULT, submit = SubmitState.Idle) }

    private fun notify(notice: Notice) = update { copy(notice = notice) }

    private fun update(change: UiState.() -> UiState) = _state.update(change)

    /** Only an unexpected analysis error carries its text as the message; the other failures keep their numbers for developer mode. */
    private fun SweepOutcome.Failed.toNotice() =
        if (reason == SweepFailure.ANALYSIS_FAILED) Notice(R.string.failure_generic, detail) else Notice(reason.messageRes(), measured = detail)

    private fun SweepFailure.messageRes() = when (this) {
        SweepFailure.NO_STEADY_KEYFRAME -> R.string.failure_no_keyframe
        SweepFailure.NO_LATERAL_MOTION -> R.string.failure_no_motion
        SweepFailure.LOST_ITEM_TRACKING -> R.string.failure_lost_item_tracking
        SweepFailure.ANALYSIS_FAILED -> R.string.failure_generic
        SweepFailure.GYRO_UNAVAILABLE -> R.string.failure_gyro
        SweepFailure.CAMERA_UNAVAILABLE -> R.string.failure_camera
        SweepFailure.UNSUPPORTED_FRAME_ASPECT -> R.string.failure_frame_aspect
    }

    private companion object {
        const val PREFS = "vixion"
        // A new key: the old "base_url" held a stale LAN address from earlier builds. A value typed in the app persists here.
        const val KEY_BASE_URL = "verifier_base_url"
        const val KEY_DEVELOPER = "developer_mode"
        const val BODY_PREVIEW_LIMIT = 300
        const val TAG = "VIXION"
    }
}
