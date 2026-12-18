package com.vixion.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vixion.R
import com.vixion.capture.Coaching
import com.vixion.capture.SweepStage
import com.vixion.capture.SweepStatus
import com.vixion.depth.DepthStatus
import com.vixion.depth.allowsSweep
import com.vixion.pipeline.CaptureLabel

@Composable
fun CaptureScreen(viewModel: VixionViewModel) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }

    if (!granted) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Wordmark(Modifier.padding(bottom = 16.dp))
            Text(stringResource(R.string.permission_needed), style = MaterialTheme.typography.bodyLarge)
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }, Modifier.padding(top = 16.dp), shape = MaterialTheme.shapes.small) {
                Text(stringResource(R.string.action_grant))
            }
        }
        return
    }

    val state by viewModel.state.collectAsStateWithLifecycle()
    val coaching by viewModel.coaching.collectAsStateWithLifecycle()
    val sweep by viewModel.sweepStatus.collectAsStateWithLifecycle()
    val depthStatus by viewModel.depthStatus.collectAsStateWithLifecycle()
    val busy = state.phase != Phase.IDLE

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Wordmark()
        CameraWithRoi(viewModel)

        if (state.phase == Phase.SWEEPING) {
            SweepProgress(sweep)
            // A polite live region: a screen reader announces each new hint without the user having to look at the screen.
            Text(
                stringResource(coaching.messageRes()),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium,
                color = coaching.color(),
            )
        } else {
            Text(stringResource(R.string.hint_place_item, viewModel.maxSweepDurationMs / 1000.0), style = MaterialTheme.typography.bodyMedium)
        }
        state.notice?.let { notice ->
            Text(stringResource(notice.resId, *listOfNotNull(notice.arg).toTypedArray()), color = MaterialTheme.colorScheme.error)
            notice.measured?.takeIf { state.developerMode }?.let { Text(stringResource(R.string.notice_measured, it), style = MaterialTheme.typography.bodySmall) }
        }
        DepthStatusLine(depthStatus)

        if (state.phase == Phase.SWEEPING) {
            Button(onClick = viewModel::finishSweep, enabled = sweep.canFinish, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
                Text(stringResource(R.string.action_finish_sweep))
            }
        } else {
            Button(onClick = viewModel::startSweep, enabled = !busy && depthStatus.allowsSweep, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
                Text(stringResource(if (busy) R.string.action_analyzing else R.string.action_start_sweep))
            }
        }
        TextButton(onClick = viewModel::useAccessibleFallback, enabled = !busy, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
            Text(stringResource(R.string.action_fallback))
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.label_judge_debug), Modifier.weight(1f))
            Switch(checked = state.debugEnabled, onCheckedChange = viewModel::setDebugEnabled, enabled = !busy)
        }
        if (!state.developerMode || state.claimIdOverride.isBlank()) {
            Text(stringResource(R.string.label_claim_id_auto), style = MaterialTheme.typography.bodySmall)
        }
        OutlinedTextField(state.orderValue, viewModel::setOrderValue, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.label_order_value)) }, singleLine = true, colors = vixionFieldColors())
        OutlinedTextField(state.baseUrl, viewModel::setBaseUrl, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.label_base_url)) }, singleLine = true, colors = vixionFieldColors())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.label_developer_mode), Modifier.weight(1f))
            Switch(checked = state.developerMode, onCheckedChange = viewModel::setDeveloperMode)
        }
        if (state.developerMode) {
            OutlinedTextField(
                state.claimIdOverride,
                viewModel::setClaimIdOverride,
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.label_claim_id_override)) },
                singleLine = true,
                enabled = !busy,
                colors = vixionFieldColors(),
            )
            CaptureLabelPicker(state.captureLabel, viewModel.labelsAvailable, enabled = !busy, onSelect = viewModel::setCaptureLabel)
            Button(onClick = viewModel::openRecorder, enabled = !busy, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) { Text(stringResource(R.string.action_open_recorder)) }
        }
        TextButton(onClick = viewModel::openCredits, shape = MaterialTheme.shapes.small) { Text(stringResource(R.string.action_credits)) }
        Tagline(Modifier.padding(bottom = 8.dp))
    }
}

/** Developer-mode ground truth for the next sweep; a plain chooser, no "matches?" hint (the label is only data). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaptureLabelPicker(selected: CaptureLabel, available: Boolean, enabled: Boolean, onSelect: (CaptureLabel) -> Unit) {
    if (!available) {
        Text(stringResource(R.string.label_capture_label_release), style = MaterialTheme.typography.bodySmall)
        return
    }
    Column {
        Text(stringResource(R.string.label_capture_label), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CaptureLabel.entries.forEach { label ->
                FilterChip(
                    selected = label == selected,
                    onClick = { onSelect(label) },
                    label = { Text(label.wireName) },
                    enabled = enabled,
                )
            }
        }
    }
}

/** 3:4 preview matching the analysis frame, with the claimed-item ROI drawn exactly where geometry measures it. */
@Composable
private fun CameraWithRoi(viewModel: VixionViewModel) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val previewView = remember { compatiblePreviewView(context) }
    var streaming by remember { mutableStateOf(false) }
    DisposableEffect(previewView, lifecycleOwner) {
        val observer = Observer<PreviewView.StreamState> { streaming = it == PreviewView.StreamState.STREAMING }
        previewView.previewStreamState.observe(lifecycleOwner, observer)
        onDispose { previewView.previewStreamState.removeObserver(observer) }
    }
    LaunchedEffect(lifecycleOwner) { viewModel.bindCamera(lifecycleOwner, previewView) }

    Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f), contentAlignment = Alignment.Center) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        if (!streaming) {
            // Over the camera surface: ink scrim with ivory text, a pair that holds on any preview.
            Text(
                stringResource(R.string.camera_starting),
                Modifier.background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.8f), MaterialTheme.shapes.small).padding(horizontal = 10.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.inverseOnSurface,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        val roiColor = MaterialTheme.colorScheme.tertiary
        val haloColor = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.7f)
        Canvas(Modifier.fillMaxSize()) {
            val fraction = viewModel.roiFraction.toFloat()
            val topLeft = Offset(size.width * (1 - fraction) / 2, size.height * (1 - fraction) / 2)
            val box = Size(size.width * fraction, size.height * fraction)
            // Dark halo under the teal line keeps the box visible over bright and dark scenes alike.
            drawRect(color = haloColor, topLeft = topLeft, size = box, style = Stroke(width = 6.dp.toPx()))
            drawRect(color = roiColor, topLeft = topLeft, size = box, style = Stroke(width = 3.dp.toPx()))
        }
    }
}

/** Ring fills from the measured on-screen horizontal motion. The timer shows the remaining cap. */
@Composable
private fun SweepProgress(sweep: SweepStatus) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(56.dp)) {
            if (sweep.stage == SweepStage.SWEEPING) {
                CircularProgressIndicator(progress = { sweep.progress }, modifier = Modifier.fillMaxSize(), strokeWidth = 6.dp, color = MaterialTheme.colorScheme.secondary, trackColor = MaterialTheme.colorScheme.outlineVariant)
                Text("%.1f".format(sweep.remainingMs / 1000.0), style = MaterialTheme.typography.labelLarge)
            } else {
                CircularProgressIndicator(modifier = Modifier.fillMaxSize(), strokeWidth = 6.dp, color = MaterialTheme.colorScheme.secondary, trackColor = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        Text(
            stringResource(
                when (sweep.stage) {
                    SweepStage.FINDING_KEYFRAME -> R.string.stage_finding_keyframe
                    SweepStage.WAITING_FOR_MOTION -> R.string.stage_waiting_for_motion
                    SweepStage.SWEEPING -> if (sweep.progress >= 1f) R.string.stage_hold_at_target else R.string.stage_sweeping
                },
            ),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
        )
        if (sweep.stage == SweepStage.SWEEPING) {
            Text(stringResource(R.string.sweep_tracked_details, sweep.roiTracks), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun DepthStatusLine(status: DepthStatus) {
    val (text, isError) = when (status) {
        DepthStatus.Off -> stringResource(R.string.model_off) to false
        DepthStatus.Loading -> stringResource(R.string.model_loading) to false
        is DepthStatus.Ready -> stringResource(R.string.model_ready, status.backend) to false
        DepthStatus.ModelMissing -> stringResource(R.string.model_missing) to true
        is DepthStatus.Failed -> stringResource(R.string.model_failed, status.message) to true
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground)
}

private fun Coaching.messageRes() = when (this) {
    Coaching.GOOD -> R.string.coaching_good
    Coaching.DONT_TILT -> R.string.coaching_dont_tilt
    Coaching.MOVE_SLOWER -> R.string.coaching_move_slower
    Coaching.TOO_DARK -> R.string.coaching_too_dark
    Coaching.TOO_BLURRY -> R.string.coaching_blurry
    Coaching.KEEP_ITEM_IN_BOX -> R.string.coaching_keep_in_box
    Coaching.DONT_SWING_AROUND -> R.string.coaching_dont_swing
    Coaching.START_SLIDING -> R.string.coaching_start_sliding
    Coaching.SLIDE_FURTHER -> R.string.coaching_slide_further
}

/** Teal-family when good, terra-family (caution) otherwise; the hint text itself always carries the meaning. */
@Composable
private fun Coaching.color() = if (this == Coaching.GOOD) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
