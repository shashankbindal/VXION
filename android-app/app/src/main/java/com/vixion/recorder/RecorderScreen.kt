package com.vixion.recorder

import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vixion.R
import com.vixion.ui.compatiblePreviewView
import com.vixion.ui.vixionFieldColors

/** Developer-only calibration recorder: video + gyro CSV + manifest rows for the Python feasibility spike. */
@Composable
fun RecorderScreen(onBack: () -> Unit, viewModel: RecorderViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val stabilization by viewModel.stabilization.collectAsStateWithLifecycle()
    val tilting by viewModel.tilting.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val previewView = remember { compatiblePreviewView(context) }
    LaunchedEffect(owner) { viewModel.bindCamera(owner, previewView) }
    DisposableEffect(Unit) { onDispose { viewModel.closeCamera() } }

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.rec_title), style = MaterialTheme.typography.titleLarge)
        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f)) { AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize()) }

        StabilizationBanner(stabilization.warning)
        state.cameraWarning?.let { Text(stringResource(R.string.rec_camera_warning, it), color = MaterialTheme.colorScheme.error) }
        if (tilting) Text(stringResource(R.string.rec_tilting), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.rec_gates_note), style = MaterialTheme.typography.bodySmall)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(state.label == ClipLabel.REAL, { viewModel.setLabel(ClipLabel.REAL) }, { Text(stringResource(R.string.rec_label_real)) })
            FilterChip(state.label == ClipLabel.REPLAY, { viewModel.setLabel(ClipLabel.REPLAY) }, { Text(stringResource(R.string.rec_label_replay)) })
            FilterChip(state.split == ClipSplit.CALIBRATION, { viewModel.setSplit(ClipSplit.CALIBRATION) }, { Text(stringResource(R.string.rec_split_calibration)) })
            FilterChip(state.split == ClipSplit.TEST, { viewModel.setSplit(ClipSplit.TEST) }, { Text(stringResource(R.string.rec_split_test)) })
        }
        OutlinedTextField(state.scene, viewModel::setScene, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rec_scene)) }, singleLine = true, colors = vixionFieldColors())
        OutlinedTextField(state.device, viewModel::setDevice, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rec_device)) }, singleLine = true, colors = vixionFieldColors())

        Button(onClick = viewModel::recordDataset, enabled = !state.recording, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
            Text(if (state.recording) stringResource(R.string.rec_recording, state.elapsedS) else stringResource(R.string.rec_record, viewModel.maxDurationS))
        }
        if (state.recording) {
            val canStop = state.elapsedS >= viewModel.minDurationS
            OutlinedButton(onClick = viewModel::stop, enabled = canStop, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
                Text(if (canStop) stringResource(R.string.rec_stop) else stringResource(R.string.rec_stop_wait, viewModel.minDurationS))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { viewModel.recordSanity(SanityKind.ROTATION_ONLY) }, enabled = !state.recording, modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.small) { Text(stringResource(R.string.rec_sanity_rotation)) }
            OutlinedButton(onClick = { viewModel.recordSanity(SanityKind.STATIC) }, enabled = !state.recording, modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.small) { Text(stringResource(R.string.rec_sanity_static)) }
        }
        Text(stringResource(R.string.rec_sanity_note), style = MaterialTheme.typography.bodySmall)
        state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

        HorizontalDivider()
        Text(stringResource(R.string.rec_clips), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.rec_folder, state.clipsPath), style = MaterialTheme.typography.bodySmall)
        state.clips.forEach { clip ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(clip.clipId, style = MaterialTheme.typography.bodyMedium)
                    Text(clip.summary, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { viewModel.delete(clip.clipId) }, enabled = !state.recording) { Text(stringResource(R.string.rec_delete)) }
            }
        }
        TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
    }
}

@Composable
private fun StabilizationBanner(warning: StabilizationWarning?) {
    when (warning) {
        null -> Text(stringResource(R.string.rec_stab_ok), style = MaterialTheme.typography.bodySmall)
        StabilizationWarning.NOT_YET_OBSERVED -> Text(stringResource(R.string.rec_stab_pending), style = MaterialTheme.typography.bodySmall)
        StabilizationWarning.VIDEO_STABILIZATION_ON -> Text(stringResource(R.string.rec_stab_video_on), color = MaterialTheme.colorScheme.error)
        StabilizationWarning.OPTICAL_STABILIZATION_ON -> Text(stringResource(R.string.rec_stab_ois_on), color = MaterialTheme.colorScheme.error)
    }
}
