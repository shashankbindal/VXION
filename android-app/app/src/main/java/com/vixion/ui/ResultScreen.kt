package com.vixion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vixion.R
import com.vixion.crypto.Signals
import com.vixion.fusion.GateCheck
import com.vixion.fusion.GateId
import com.vixion.fusion.GateReport
import com.vixion.pipeline.AssessmentResult

@Composable
fun ResultScreen(viewModel: VixionViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val result = state.result ?: return
    val text = result.assessment.verdict.text()

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.attempt?.let { attempt ->
            Text(stringResource(R.string.result_claim_id, attempt.claimId), style = MaterialTheme.typography.titleMedium)
            // The developer ground-truth label is shown only in developer mode.
            attempt.captureLabel?.takeIf { state.developerMode }?.let { Text(stringResource(R.string.result_claim_label, it.wireName), style = MaterialTheme.typography.labelMedium) }
        }
        Text(stringResource(text.title), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Text(stringResource(text.detail), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.result_on_device), style = MaterialTheme.typography.bodySmall)
        result.assessment.insufficientReason?.let { Text(stringResource(it.textRes()), style = MaterialTheme.typography.bodyMedium) }
        GateFailure(result)
        ScoreBandView(result, state.developerMode)

        HorizontalDivider()
        GateTable(result)
        HorizontalDivider()
        SignalTable(result.signals)

        result.debug?.takeIf { state.debugEnabled }?.let {
            HorizontalDivider()
            JudgeDebugPanel(it)
        }

        HorizontalDivider()
        val sent = (state.submit as? SubmitState.Done)?.httpStatus in 200..299
        // One submission per sweep: a second one would reuse this sweep's claim id. Start a new capture instead.
        Button(onClick = viewModel::submit, enabled = state.submit != SubmitState.InFlight && !sent, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_submit))
        }
        when (val submit = state.submit) {
            SubmitState.Idle -> Unit
            SubmitState.InFlight -> Text(stringResource(R.string.submit_in_flight))
            is SubmitState.Done -> {
                val sentId = state.attempt?.claimId
                when {
                    submit.serverClaimId == null -> Unit
                    submit.serverClaimId == sentId -> {
                        Text(stringResource(R.string.submit_claim_recorded, submit.serverClaimId), style = MaterialTheme.typography.titleSmall)
                        submit.verified?.let {
                            Text(stringResource(if (it) R.string.submit_provenance_ok else R.string.submit_provenance_failed))
                        }
                    }
                    else -> Text(stringResource(R.string.submit_claim_mismatch, submit.serverClaimId, sentId.orEmpty()), color = MaterialTheme.colorScheme.error)
                }
                Text(stringResource(R.string.submit_result, submit.httpStatus, submit.body))
            }
            is SubmitState.Failed -> Text(stringResource(R.string.submit_failed, submit.message), color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(onClick = viewModel::newCapture, enabled = state.submit != SubmitState.InFlight, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_new_capture)) }
        TextButton(onClick = viewModel::openCredits) { Text(stringResource(R.string.action_credits)) }
    }
}

/**
 * The fused score against the configured suspect / pass thresholds. Describes only where the measurement falls; it is
 * not an approval or a fraud finding. The bar is the 0..1 score range with the two thresholds marked.
 */
@Composable
private fun ScoreBandView(result: AssessmentResult, developerMode: Boolean) {
    val score = result.assessment.score
    val band = result.band
    if (band == null || (score == null && !developerMode)) return
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline
    val marker = MaterialTheme.colorScheme.error
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.score_title), style = MaterialTheme.typography.titleMedium)
        if (score == null) {
            Text(stringResource(R.string.score_not_scored), style = MaterialTheme.typography.bodyMedium)
        } else {
            val position = when {
                score >= band.tauHigh -> R.string.score_pos_high
                score <= band.tauLow -> R.string.score_pos_low
                else -> R.string.score_pos_between
            }
            Text(
                stringResource(R.string.score_line, score, band.tauLow, band.tauHigh, stringResource(position)),
                style = MaterialTheme.typography.bodyMedium,
            )
            Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                val y = size.height / 2
                drawLine(outline, Offset(0f, y), Offset(size.width, y), strokeWidth = 4.dp.toPx())
                for (tau in listOf(band.tauLow, band.tauHigh)) {
                    val x = (tau.coerceIn(0.0, 1.0) * size.width).toFloat()
                    drawLine(primary, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                }
                drawCircle(marker, 6.dp.toPx(), Offset((score.coerceIn(0.0, 1.0) * size.width).toFloat(), y))
            }
        }
        Text(
            stringResource(if (band.useDepth) R.string.score_mode_depth else R.string.score_mode_geometry),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** The check that decided the result, with its measured value against the threshold. */
@Composable
private fun GateFailure(result: AssessmentResult) {
    val failed = GateReport.firstFailure(result.gates) ?: return
    Text(
        stringResource(R.string.gate_failed_line, stringResource(failed.id.labelRes()), failed.measured, failed.required),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.error,
    )
}

/** Every check in engine order, plus how the sweep was timed: precise enough to read back when reporting a problem. */
@Composable
private fun GateTable(result: AssessmentResult) {
    if (result.gates.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.gates_title), style = MaterialTheme.typography.titleMedium)
        result.timing?.let { t ->
            Text(
                stringResource(R.string.gate_timing, t.holdMs / 1000.0, t.slideMs / 1000.0, t.slideFrames, result.measuredFps ?: 0.0),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        result.gates.forEach { GateRow(it) }
    }
}

@Composable
private fun GateRow(check: GateCheck) {
    val status = when (check.passed) {
        true -> stringResource(R.string.gate_pass)
        false -> stringResource(R.string.gate_fail)
        null -> stringResource(R.string.gate_skipped)
    }
    val color = if (check.passed == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(check.id.labelRes()), style = MaterialTheme.typography.bodyMedium, color = color)
            Text(status, style = MaterialTheme.typography.bodyMedium, color = color)
        }
        Text(stringResource(R.string.gate_values, check.measured, check.required), style = MaterialTheme.typography.bodySmall)
    }
}

private fun GateId.labelRes() = when (this) {
    GateId.GYRO_SYNC -> R.string.gate_gyro_sync
    GateId.ROI_KEYPOINTS -> R.string.gate_keypoints
    GateId.QUADRANT_COVERAGE -> R.string.gate_coverage
    GateId.TRANSLATION -> R.string.gate_translation
    GateId.GATE_VIOLATIONS -> R.string.gate_violations
    GateId.HOMOGRAPHY -> R.string.gate_homography
    GateId.HOMOGRAPHY_SANITY -> R.string.gate_homography_sanity
    GateId.DEPTH_VARIANCE -> R.string.gate_depth_variance
    GateId.DEPTH_CORRELATION -> R.string.gate_correlation
    GateId.FUSED_SCORE -> R.string.gate_score
}

@Composable
private fun SignalTable(signals: Signals) {
    val missing = stringResource(R.string.not_computed)
    fun fmt(value: Double?) = value?.let { "%.4f".format(it) } ?: missing
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.signals_title), style = MaterialTheme.typography.titleMedium)
        SignalRow(R.string.signal_rho, fmt(signals.spearmanRho))
        SignalRow(R.string.signal_residual, fmt(signals.roiHomographyResidual))
        SignalRow(R.string.signal_variance, fmt(signals.depthVariance))
        SignalRow(R.string.signal_keypoints, signals.roiKeypoints.toString())
        SignalRow(R.string.signal_backend, signals.inferenceBackend)
        SignalRow(R.string.signal_latency, signals.latencyMs.toString())
    }
}

@Composable
private fun SignalRow(labelRes: Int, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
