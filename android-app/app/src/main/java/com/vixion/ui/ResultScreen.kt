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
import androidx.compose.ui.semantics.semantics
import com.vixion.fusion.Verdict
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
        Wordmark()
        state.attempt?.let { attempt ->
            Text(stringResource(R.string.result_claim_id, attempt.claimId), style = MaterialTheme.typography.titleMedium)
            // The developer ground-truth label is shown only in developer mode.
            attempt.captureLabel?.takeIf { state.developerMode }?.let { Text(stringResource(R.string.result_claim_label, it.wireName), style = MaterialTheme.typography.labelMedium) }
        }
        VerdictBanner(result.assessment.verdict, text)
        Text(stringResource(R.string.result_on_device), style = MaterialTheme.typography.bodySmall)
        result.assessment.insufficientReason?.let { Text(stringResource(it.textRes()), style = MaterialTheme.typography.bodyMedium) }
        GateFailure(result)
        ScoreBandView(result, state.developerMode)

        GateTable(result)
        SignalTable(result.signals)

        result.debug?.takeIf { state.debugEnabled }?.let {
            VixionCard(Modifier.fillMaxWidth()) { JudgeDebugPanel(it) }
        }

        HorizontalDivider()
        val sent = (state.submit as? SubmitState.Done)?.httpStatus in 200..299
        // One submission per sweep: a second one would reuse this sweep's claim id. Start a new capture instead.
        Button(onClick = viewModel::submit, enabled = state.submit != SubmitState.InFlight && !sent, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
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
        OutlinedButton(onClick = viewModel::newCapture, enabled = state.submit != SubmitState.InFlight, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) { Text(stringResource(R.string.action_new_capture)) }
        TextButton(onClick = viewModel::openCredits, shape = MaterialTheme.shapes.small) { Text(stringResource(R.string.action_credits)) }
        Tagline(Modifier.padding(bottom = 8.dp))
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
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = onContainer,
        border = BorderStroke(1.dp, onContainer.copy(alpha = 0.4f)),
    ) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            VerdictIcon(verdict, onContainer)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(text.title), style = MaterialTheme.typography.headlineSmall)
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
        Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
