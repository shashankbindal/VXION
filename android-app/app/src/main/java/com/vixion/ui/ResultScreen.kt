package com.vixion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import com.vixion.fusion.Verdict
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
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
    val verdict = result.assessment.verdict
    val busy = state.submit == SubmitState.InFlight
    val recorded = state.receiptRecorded
    val sendFailed = !recorded && (state.submit is SubmitState.Failed || state.submit is SubmitState.Done)
    val retryFirst = verdict == Verdict.INSUFFICIENT_EVIDENCE || verdict == Verdict.RECAPTURE_SUSPECTED
    val retryPrimary = retryFirst && !busy && !sendFailed && !recorded
    var details by rememberSaveable(state.attempt?.claimId, state.debugEnabled) { mutableStateOf(state.debugEnabled) }

    val sendLabel = when {
        busy -> R.string.submit_in_flight
        sendFailed -> R.string.action_retry_send
        verdict == Verdict.ACCESSIBLE_FALLBACK -> R.string.action_send_photo
        retryFirst -> R.string.action_send_for_review
        else -> R.string.action_submit
    }
    val primaryLabel = when {
        recorded -> R.string.action_done
        retryPrimary -> R.string.action_try_again
        else -> sendLabel
    }
    val text = when {
        recorded -> VerdictText(R.string.result_sent_title, R.string.result_sent_detail)
        sendFailed -> VerdictText(R.string.result_send_failed_title, R.string.result_send_failed_detail)
        else -> verdict.text()
    }
    val banner = when {
        recorded -> Verdict.CAPTURE_CHECKS_PASSED
        sendFailed -> Verdict.INSUFFICIENT_EVIDENCE
        else -> verdict
    }

    if (state.confirmingDiscard) {
        AlertDialog(
            onDismissRequest = viewModel::keepResult,
            title = { Text(stringResource(R.string.discard_unsent)) },
            confirmButton = {
                TextButton(onClick = viewModel::newCapture, modifier = Modifier.heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.action_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::keepResult, modifier = Modifier.heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.action_keep))
                }
            },
        )
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Wordmark()
        VerdictBanner(banner, text)
        Button(
            onClick = {
                if (recorded || retryPrimary) viewModel.requestNewCapture()
                else viewModel.submit()
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(primaryLabel))
        }
        if (!recorded && !busy) {
            OutlinedButton(
                onClick = { if (retryPrimary) viewModel.submit() else viewModel.requestNewCapture() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) {
                Text(stringResource(if (retryPrimary) sendLabel else R.string.action_new_capture))
            }
        }

        if (recorded) {
            val receipt = (state.submit as? SubmitState.Done)?.serverClaimId
            if (receipt != null) SelectionContainer {
                Text(stringResource(R.string.result_reference, receipt), style = MaterialTheme.typography.labelMedium)
            }
        }
        if (state.developerMode) {
            val expandedLabel = stringResource(R.string.details_expanded)
            val collapsedLabel = stringResource(R.string.details_collapsed)
            TextButton(
                onClick = { details = !details },
                modifier = Modifier.heightIn(min = 48.dp).semantics {
                    stateDescription = if (details) expandedLabel else collapsedLabel
                },
            ) {
                Text(stringResource(R.string.reviewer_details))
            }
            if (details) {
                state.attempt?.let { attempt ->
                    Text(stringResource(R.string.result_claim_id, attempt.claimId), style = MaterialTheme.typography.labelMedium)
                    attempt.captureLabel?.let {
                        Text(stringResource(R.string.result_claim_label, it.wireName), style = MaterialTheme.typography.labelMedium)
                    }
                }
                result.assessment.insufficientReason?.let { Text(stringResource(it.textRes())) }
                when (val submit = state.submit) {
                    is SubmitState.Done -> {
                        Text(stringResource(R.string.submit_result, submit.httpStatus, submit.body), style = MaterialTheme.typography.bodySmall)
                    }
                    is SubmitState.Failed -> {
                        Text(stringResource(R.string.submit_failed, submit.message), style = MaterialTheme.typography.bodySmall)
                    }
                    SubmitState.Idle, SubmitState.InFlight -> Unit
                }
                if (verdict != Verdict.ACCESSIBLE_FALLBACK) {
                    GateFailure(result)
                    ScoreBandView(result)
                    GateTable(result)
                    SignalTable(result.signals)
                    Text(stringResource(R.string.preliminary_thresholds), style = MaterialTheme.typography.bodySmall)
                    result.debug?.takeIf { state.debugEnabled }?.let {
                        VixionCard(Modifier.fillMaxWidth()) { JudgeDebugPanel(it) }
                    }
                }
            }
        }
    }
}

/**
 * The fused score against the configured suspect / pass thresholds. Describes only where the measurement falls; it is
 * not an approval or a fraud finding. The bar is the 0..1 score range with the two thresholds marked.
 */
@Composable
private fun ScoreBandView(result: AssessmentResult) {
    val score = result.assessment.score
    val band = result.band ?: return
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline
    val marker = MaterialTheme.colorScheme.error
    VixionCard(Modifier.fillMaxWidth()) {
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
            stringResource(if (band.fusesDepth) R.string.score_mode_depth else R.string.score_mode_geometry),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * Verdict card. Colour family plus icon plus the verdict's own words (never colour alone): teal = capture checks
 * passed, terra = recapture suspected, navy = insufficient evidence / standard review.
 */
@Composable
private fun VerdictBanner(verdict: Verdict, text: VerdictText) {
    val scheme = MaterialTheme.colorScheme
    val (container, onContainer) = when (verdict) {
        Verdict.CAPTURE_CHECKS_PASSED -> scheme.secondaryContainer to scheme.onSecondaryContainer
        Verdict.RECAPTURE_SUSPECTED -> scheme.errorContainer to scheme.onErrorContainer
        Verdict.INSUFFICIENT_EVIDENCE, Verdict.ACCESSIBLE_FALLBACK -> scheme.primaryContainer to scheme.onPrimaryContainer
    }
    Surface(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = onContainer,
        border = BorderStroke(1.dp, onContainer.copy(alpha = 0.4f)),
    ) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            VerdictIcon(verdict, onContainer)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(text.title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(text.detail), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Check mark / warning triangle / info circle, drawn so no icon dependency is needed. Decorative: the title says it. */
@Composable
private fun VerdictIcon(verdict: Verdict, tint: Color) {
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (verdict) {
            Verdict.CAPTURE_CHECKS_PASSED -> {
                drawCircle(tint, radius = w / 2 - 1.dp.toPx(), style = stroke)
                drawPath(Path().apply { moveTo(w * 0.28f, w * 0.52f); lineTo(w * 0.44f, w * 0.68f); lineTo(w * 0.74f, w * 0.34f) }, tint, style = stroke)
            }
            Verdict.RECAPTURE_SUSPECTED -> {
                drawPath(Path().apply { moveTo(w / 2, w * 0.1f); lineTo(w * 0.94f, w * 0.88f); lineTo(w * 0.06f, w * 0.88f); close() }, tint, style = stroke)
                drawLine(tint, Offset(w / 2, w * 0.38f), Offset(w / 2, w * 0.60f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(tint, radius = 1.2.dp.toPx(), center = Offset(w / 2, w * 0.74f))
            }
            Verdict.INSUFFICIENT_EVIDENCE, Verdict.ACCESSIBLE_FALLBACK -> {
                drawCircle(tint, radius = w / 2 - 1.dp.toPx(), style = stroke)
                drawLine(tint, Offset(w / 2, w * 0.46f), Offset(w / 2, w * 0.72f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(tint, radius = 1.2.dp.toPx(), center = Offset(w / 2, w * 0.30f))
            }
        }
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
    VixionCard(Modifier.fillMaxWidth()) {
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
    val color = if (check.passed == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Column(Modifier.padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(check.id.labelRes()), Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium, color = color)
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
    GateId.BACKGROUND_LEAKAGE -> R.string.gate_leakage
    GateId.HOMOGRAPHY -> R.string.gate_homography
    GateId.HOMOGRAPHY_SANITY -> R.string.gate_homography_sanity
    GateId.DEPTH_VARIANCE -> R.string.gate_depth_variance
    GateId.DEPTH_CORRELATION -> R.string.gate_correlation
    GateId.RELIEF_EVIDENCE -> R.string.gate_relief
    GateId.FUSED_SCORE -> R.string.gate_score
    GateId.DEPTH_VETO -> R.string.gate_depth_veto
}

@Composable
private fun SignalTable(signals: Signals) {
    val missing = stringResource(R.string.not_computed)
    fun fmt(value: Double?) = value?.let { "%.4f".format(it) } ?: missing
    VixionCard(Modifier.fillMaxWidth()) {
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
        Text(stringResource(labelRes), Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
