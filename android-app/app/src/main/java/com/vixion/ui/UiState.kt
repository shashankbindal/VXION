package com.vixion.ui

import androidx.annotation.StringRes
import com.vixion.R
import com.vixion.fusion.InsufficientReason
import com.vixion.fusion.Verdict
import com.vixion.pipeline.AssessmentResult
import com.vixion.pipeline.CaptureLabel
import com.vixion.pipeline.ClaimAttempt

enum class Screen { CAPTURE, RESULT, SETTINGS, ONBOARDING, CREDITS, RECORDER }

enum class ServerStatus { CHECKING, REACHABLE, UNREACHABLE, UNCONFIGURED }

enum class Phase { IDLE, SWEEPING, ANALYZING, CANCELLING }

/** A user-facing message: a string resource plus an optional formatted argument and the measured values behind it (developer mode only). */
data class Notice(@StringRes val resId: Int, val arg: String? = null, val measured: String? = null)

sealed interface SubmitState {
    data object Idle : SubmitState
    data object InFlight : SubmitState
    /** [serverClaimId] is the claim_id the verifier recorded (parsed from its answer), to show it matches what was sent. */
    data class Done(val httpStatus: Int, val body: String, val serverClaimId: String?, val verified: Boolean?) : SubmitState
    data class Failed(val message: String) : SubmitState
}

data class UiState(
    val screen: Screen = Screen.CAPTURE,
    val phase: Phase = Phase.IDLE,
    val notice: Notice? = null,
    val result: AssessmentResult? = null,
    val submit: SubmitState = SubmitState.Idle,
    val debugEnabled: Boolean = false,
    /** Unlocks the calibration Recorder; off by default so end users never see it. */
    val developerMode: Boolean = false,
    /** Developer-mode manual claim id; blank (the default) means a fresh id is generated for every sweep. */
    val claimIdOverride: String = "",
    /** Developer-mode ground-truth label for the next sweep; only sent from debug builds in developer mode. */
    val captureLabel: CaptureLabel = CaptureLabel.UNLABELED,
    /** Claim of the sweep on screen (set when the sweep starts); null before the first sweep. */
    val attempt: ClaimAttempt? = null,
    val orderValue: String = "2500",
    val baseUrl: String,
    val serverStatus: ServerStatus = ServerStatus.UNCONFIGURED,
    val confirmingDiscard: Boolean = false,
)

val UiState.receiptRecorded: Boolean
    get() {
        val receipt = submit as? SubmitState.Done ?: return false
        return receipt.httpStatus in 200..299 && receipt.serverClaimId != null && receipt.serverClaimId == attempt?.claimId
    }

/** Honest wording per verdict: never "approved" and never "fraud". */
data class VerdictText(@StringRes val title: Int, @StringRes val detail: Int)

fun Verdict.text() = when (this) {
    Verdict.CAPTURE_CHECKS_PASSED -> VerdictText(R.string.verdict_passed, R.string.verdict_passed_detail)
    Verdict.INSUFFICIENT_EVIDENCE -> VerdictText(R.string.verdict_insufficient, R.string.verdict_insufficient_detail)
    Verdict.RECAPTURE_SUSPECTED -> VerdictText(R.string.verdict_recapture, R.string.verdict_recapture_detail)
    Verdict.ACCESSIBLE_FALLBACK -> VerdictText(R.string.verdict_fallback, R.string.verdict_fallback_detail)
}

@StringRes
fun InsufficientReason.textRes() = when (this) {
    InsufficientReason.TOO_FEW_KEYPOINTS -> R.string.reason_few_keypoints
    InsufficientReason.POOR_SPATIAL_COVERAGE -> R.string.reason_coverage
    InsufficientReason.TOO_LITTLE_TRANSLATION -> R.string.reason_translation
    InsufficientReason.GYRO_NOT_SYNCHRONIZED -> R.string.reason_gyro_sync
    InsufficientReason.TOO_MANY_GATE_VIOLATIONS -> R.string.reason_violations
    InsufficientReason.HOMOGRAPHY_FIT_FAILED -> R.string.reason_homography_fit_failed
    InsufficientReason.DEGENERATE_HOMOGRAPHY -> R.string.reason_degenerate_homography
    InsufficientReason.FLAT_SCENE -> R.string.reason_flat
    InsufficientReason.DEGENERATE_CORRELATION -> R.string.reason_degenerate
    InsufficientReason.SCORE_IN_UNCERTAIN_BAND -> R.string.reason_uncertain
    InsufficientReason.LOW_RELIEF_EVIDENCE -> R.string.reason_low_relief
    InsufficientReason.DEPTH_CONTRADICTS_GEOMETRY -> R.string.reason_depth_contradicts
}
