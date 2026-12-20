package com.vixion.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as BitmapColor
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vixion.BuildConfig
import com.vixion.R
import com.vixion.capture.Coaching
import com.vixion.capture.SweepStage
import com.vixion.capture.SweepStatus
import com.vixion.depth.DepthStatus
import com.vixion.depth.allowsSweep
import kotlinx.coroutines.delay

@Composable
fun CaptureScreen(viewModel: VixionViewModel) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val coaching by viewModel.coaching.collectAsStateWithLifecycle()
    val sweep by viewModel.sweepStatus.collectAsStateWithLifecycle()
    val depthStatus by viewModel.depthStatus.collectAsStateWithLifecycle()
    val busy = state.phase != Phase.IDLE
    val sweeping = state.phase == Phase.SWEEPING
    val prefs = remember(context) { context.getSharedPreferences("vixion", android.content.Context.MODE_PRIVATE) }
    fun cameraAllowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    var granted by remember { mutableStateOf(cameraAllowed()) }
    var asked by remember { mutableStateOf(prefs.getBoolean("camera_permission_requested", false)) }
    var rationale by remember { mutableStateOf(false) }
    var streaming by remember { mutableStateOf(false) }
    var bindingAttempt by remember { mutableStateOf(0) }
    var confirmReview by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        rationale = activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { viewModel.useAccessibleFallback(it) }
    }
    DisposableEffect(lifecycleOwner, activity) {
        fun refresh() {
            granted = cameraAllowed()
            rationale = activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true
        }
        refresh()
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val blocked = asked && !rationale && !granted
    val cameraReady = granted && streaming
    val canStart = cameraReady && depthStatus.allowsSweep && !busy
    val usePicker = !cameraReady

    SweepHaptics(sweeping, sweep, coaching)
    if (confirmReview) {
        AlertDialog(
            onDismissRequest = { confirmReview = false },
            title = { Text(stringResource(R.string.standard_review_title)) },
            text = { Text(stringResource(if (usePicker) R.string.standard_review_existing else R.string.standard_review_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReview = false
                    if (usePicker) photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    else viewModel.useAccessibleFallback()
                }, modifier = Modifier.heightIn(min = 56.dp)) {
                    Text(stringResource(if (usePicker) R.string.action_choose_photo else R.string.action_take_photo))
                }
            },
            dismissButton = { TextButton(onClick = { confirmReview = false }, modifier = Modifier.heightIn(min = 56.dp)) {
                Text(stringResource(R.string.action_cancel))
            } },
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val previewWidth = minOf(maxHeight * 0.4125f, 345.dp)
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Wordmark(Modifier.weight(1f))
                    TextButton(onClick = viewModel::openSettings, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.action_settings))
                    }
                }
                if (granted) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CameraWithRoi(viewModel, sweeping, sweep, coaching, bindingAttempt, previewWidth) { streaming = it }
                    }
                    if (sweeping) SweepProgress(sweep)
                    else Text(stringResource(R.string.hint_place_item), style = MaterialTheme.typography.bodyMedium)
                } else {
                    VixionCard(Modifier.fillMaxWidth()) {
                        if (blocked) Text(stringResource(R.string.camera_turned_off), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.permission_needed), style = MaterialTheme.typography.bodyLarge)
                        Button(
                            onClick = {
                                if (blocked) {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                                } else {
                                    asked = true
                                    prefs.edit().putBoolean("camera_permission_requested", true).apply()
                                    permission.launch(Manifest.permission.CAMERA)
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        ) { Text(stringResource(if (blocked) R.string.action_open_app_settings else R.string.action_grant)) }
                    }
                }

                state.notice?.let { notice ->
                    VixionCard(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                        Text(stringResource(notice.resId, *listOfNotNull(notice.arg).toTypedArray()), style = MaterialTheme.typography.bodyMedium)
                        notice.measured?.takeIf { state.developerMode }?.let { Text(stringResource(R.string.notice_measured, it), style = MaterialTheme.typography.bodySmall) }
                        val settingsRequired = notice.resId == R.string.server_address_needed ||
                            notice.resId == R.string.order_value_invalid || notice.resId == R.string.failure_claim_id
                        TextButton(
                            onClick = {
                                when {
                                    settingsRequired -> viewModel.openSettings()
                                    canStart -> viewModel.startSweep()
                                    granted && !streaming -> bindingAttempt++
                                }
                            },
                            enabled = !busy && (settingsRequired || canStart || (granted && !streaming)),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(if (settingsRequired) R.string.action_settings else R.string.action_try_again)) }
                    }
                }
                if (depthStatus is DepthStatus.Failed || depthStatus == DepthStatus.ModelMissing) {
                    Text(stringResource(R.string.motion_unavailable), style = MaterialTheme.typography.bodySmall)
                }
            }

            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (BuildConfig.DEBUG && !busy) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ServerIndicator(state.serverStatus)
                        val amount = (state.orderValue.toIntOrNull() ?: 0).takeIf { it > 0 }
                        if (amount != null) Text(
                            stringResource(R.string.demo_order_value, java.text.NumberFormat.getIntegerInstance().format(amount)),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                if (sweeping) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = viewModel::cancelSweep, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                            Text(stringResource(R.string.action_cancel))
                        }
                        Button(onClick = viewModel::finishSweep, enabled = sweep.canFinish, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                            Text(stringResource(R.string.action_finish_sweep))
                        }
                    }
                } else if (granted) {
                    val label = when {
                        state.phase == Phase.CANCELLING -> R.string.action_cancelling
                        busy -> R.string.action_analyzing
                        depthStatus == DepthStatus.Loading -> R.string.action_getting_ready
                        else -> R.string.action_start_sweep
                    }
                    Button(onClick = viewModel::startSweep, enabled = canStart, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text(stringResource(label))
                    }
                }
                if (!busy) OutlinedButton(
                    onClick = { confirmReview = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) { Text(stringResource(R.string.action_fallback)) }
            }
        }
    }
}

@Composable
private fun SweepHaptics(sweeping: Boolean, sweep: SweepStatus, coaching: Coaching) {
    val haptics = LocalHapticFeedback.current
    val target = sweep.stage == SweepStage.SWEEPING && sweep.progress >= 1f
    var lastWarningAt by remember { mutableStateOf(0L) }
    LaunchedEffect(sweeping) {
        if (sweeping) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
    }
    LaunchedEffect(sweeping, target) {
        if (sweeping && target) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
    }
    LaunchedEffect(sweeping, coaching) {
        if (sweeping && coaching.isWarning()) {
            delay(300)
            val now = SystemClock.elapsedRealtime()
            if (now - lastWarningAt >= 900) {
                haptics.performHapticFeedback(HapticFeedbackType.Reject)
                lastWarningAt = now
            }
        }
    }
}

@Composable
private fun CameraWithRoi(
    viewModel: VixionViewModel,
    sweeping: Boolean,
    sweep: SweepStatus,
    coaching: Coaching,
    bindingAttempt: Int,
    previewWidth: androidx.compose.ui.unit.Dp,
    onStreaming: (Boolean) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val previewView = remember { compatiblePreviewView(context) }
    var streaming by remember { mutableStateOf(false) }
    var tooDark by remember { mutableStateOf(false) }
    DisposableEffect(previewView, lifecycleOwner) {
        val observer = Observer<PreviewView.StreamState> {
            streaming = it == PreviewView.StreamState.STREAMING
            onStreaming(streaming)
        }
        previewView.previewStreamState.observe(lifecycleOwner, observer)
        onDispose {
            previewView.previewStreamState.removeObserver(observer)
            onStreaming(false)
        }
    }
    LaunchedEffect(lifecycleOwner, bindingAttempt) { viewModel.bindCamera(lifecycleOwner, previewView) }
    LaunchedEffect(previewView, streaming, sweeping) {
        tooDark = false
        while (streaming && !sweeping) {
            delay(1200)
            // TextureView can sample the displayed frame directly at low resolution.
            val texture = previewView.getChildAt(0) as? android.view.TextureView ?: break
            val frame = texture.takeIf { it.isAvailable }?.getBitmap(12, 16) ?: continue
            try {
                var luma = 0.0
                for (y in 4..11) for (x in 3..8) {
                    val pixel = frame.getPixel(x, y)
                    luma += BitmapColor.red(pixel) * 0.299 + BitmapColor.green(pixel) * 0.587 + BitmapColor.blue(pixel) * 0.114
                }
                tooDark = luma / 48 < viewModel.minPreviewLuma
            } finally {
                frame.recycle()
            }
        }
    }

    val description = stringResource(R.string.camera_preview_description)
    val roiColor = MaterialTheme.colorScheme.tertiary
    val haloColor = Color.Black.copy(alpha = 0.7f)
    Box(Modifier.widthIn(max = previewWidth).fillMaxWidth().aspectRatio(3f / 4f).semantics { contentDescription = description }) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            val fraction = viewModel.roiFraction.toFloat()
            val topLeft = Offset(size.width * (1 - fraction) / 2, size.height * (1 - fraction) / 2)
            val box = Size(size.width * fraction, size.height * fraction)
            drawRect(haloColor, topLeft, box, style = Stroke(width = 6.dp.toPx()))
            drawRect(roiColor, topLeft, box, style = Stroke(width = 3.dp.toPx()))
        }
        val hint = when {
            !streaming -> R.string.camera_starting
            sweeping && coaching != Coaching.GOOD -> coaching.messageRes()
            sweeping && sweep.progress >= 1f -> R.string.stage_hold_at_target
            sweeping && sweep.stage == SweepStage.FINDING_KEYFRAME -> R.string.stage_finding_keyframe
            sweeping && sweep.stage == SweepStage.WAITING_FOR_MOTION -> R.string.stage_waiting_for_motion
            sweeping -> R.string.coaching_good
            tooDark -> R.string.coaching_too_dark
            else -> R.string.preview_placement
        }
        Surface(
            Modifier.align(Alignment.TopCenter).padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = Color(0xFFFAF5E9),
            contentColor = Color(0xFF14283F),
            shape = MaterialTheme.shapes.small,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if ((sweeping && coaching.isWarning()) || tooDark) {
                    Canvas(Modifier.padding(start = 7.dp).size(width = 3.dp, height = 20.dp)) { drawRect(Color(0xFFA44832)) }
                }
                Text(stringResource(hint), Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        if (sweeping) MotionGuide(sweep, Modifier.align(Alignment.BottomCenter).padding(12.dp))
    }
}

@Composable
private fun MotionGuide(sweep: SweepStatus, modifier: Modifier = Modifier) {
    val moving = sweep.stage != SweepStage.FINDING_KEYFRAME && sweep.progress < 1f
    val arrow = if (moving) {
        val transition = rememberInfiniteTransition(label = "slide guide")
        transition.animateFloat(0f, 1f, infiniteRepeatable(tween(3000, easing = LinearEasing)), label = "slide direction").value
    } else sweep.progress
    Surface(modifier, color = Color(0xE614283F), shape = MaterialTheme.shapes.small) {
        Canvas(Modifier.fillMaxWidth().height(38.dp).padding(horizontal = 17.dp)) {
            val start = 7.dp.toPx()
            val end = size.width - start
            val y = size.height / 2
            val x = start + (end - start) * arrow
            val progressX = start + (end - start) * sweep.progress.coerceIn(0f, 1f)
            val track = Color(0xFFB8C3CA)
            val fill = Color(0xFF80DBC9)
            drawLine(track, Offset(start, y), Offset(end, y), strokeWidth = 2.dp.toPx())
            drawLine(fill, Offset(start, y), Offset(progressX, y), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(fill, 4.dp.toPx(), Offset(start, y))
            drawCircle(track, 5.dp.toPx(), Offset(end, y), style = Stroke(width = 2.dp.toPx()))
            if (moving) {
                drawLine(Color.White, Offset(x - 8.dp.toPx(), y - 5.dp.toPx()), Offset(x, y), 2.dp.toPx(), StrokeCap.Round)
                drawLine(Color.White, Offset(x, y), Offset(x - 8.dp.toPx(), y + 5.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
            } else if (sweep.stage == SweepStage.FINDING_KEYFRAME) {
                drawRect(Color.White, Offset(start - 5.dp.toPx(), y - 9.dp.toPx()), Size(10.dp.toPx(), 18.dp.toPx()), style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
}

@Composable
private fun SweepProgress(sweep: SweepStatus) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val progress = sweep.progress.coerceIn(0f, 1f)
        if (sweep.stage == SweepStage.SWEEPING) {
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.size(46.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) },
                color = MaterialTheme.colorScheme.secondary,
            )
        } else {
            CircularProgressIndicator(modifier = Modifier.size(46.dp), color = MaterialTheme.colorScheme.secondary)
        }
        Text(
            stringResource(when (sweep.stage) {
                SweepStage.FINDING_KEYFRAME -> R.string.stage_finding_keyframe
                SweepStage.WAITING_FOR_MOTION -> R.string.stage_waiting_for_motion
                SweepStage.SWEEPING -> if (progress >= 1f) R.string.stage_hold_at_target else R.string.stage_sweeping
            }),
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
internal fun DepthStatusLine(status: DepthStatus) {
    val text = when (status) {
        DepthStatus.Off -> stringResource(R.string.model_off)
        DepthStatus.Loading -> stringResource(R.string.model_loading)
        is DepthStatus.Ready -> stringResource(R.string.model_ready, status.backend)
        DepthStatus.ModelMissing -> stringResource(R.string.model_missing)
        is DepthStatus.Failed -> stringResource(R.string.model_failed, status.message)
    }
    Text(text, style = MaterialTheme.typography.bodySmall)
}

private fun Coaching.isWarning() = when (this) {
    Coaching.DONT_TILT, Coaching.MOVE_SLOWER, Coaching.TOO_DARK, Coaching.TOO_BLURRY,
    Coaching.KEEP_ITEM_IN_BOX, Coaching.DONT_SWING_AROUND -> true
    else -> false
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
