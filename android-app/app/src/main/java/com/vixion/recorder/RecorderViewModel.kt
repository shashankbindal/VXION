package com.vixion.recorder

import android.app.Application
import androidx.camera.view.PreviewView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.vixion.VixionApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class RecorderUiState(
    val label: ClipLabel = ClipLabel.REAL,
    val split: ClipSplit = ClipSplit.CALIBRATION,
    val scene: String = "",
    val device: String = "",
    val recording: Boolean = false,
    /** Seconds since the record tap, updated while [recording]. */
    val elapsedS: Double = 0.0,
    val clips: List<ClipRecord> = emptyList(),
    val message: String? = null,
    /** Why clips from this camera would not match the app's analysis (not the main 1x camera, or not 4:3 video). */
    val cameraWarning: String? = null,
    val clipsPath: String = "",
)

class RecorderViewModel(application: Application) : AndroidViewModel(application) {

    private val camera = ClipCamera(application)
    private val store = ClipStore(File(requireNotNull(application.getExternalFilesDir(null)) { "external storage unavailable" }, "clips"))
    private val captureConfig = (application as VixionApp).captureConfig
    private val recorder = ClipRecorder(application, camera, store, captureConfig)
    val maxDurationS: Double = captureConfig.recorderMaxDurationMs / 1000.0
    /** Manual stop is offered only once the clip can hold a full sweep (keyframe + motion trigger + sweep window). */
    val minDurationS: Double = captureConfig.recorderMinDurationMs / 1000.0

    private val _state = MutableStateFlow(RecorderUiState(clips = store.list(), clipsPath = store.directory.absolutePath))
    val state: StateFlow<RecorderUiState> = _state.asStateFlow()
    val stabilization: StateFlow<StabilizationStatus> = camera.stabilization
    val tilting: StateFlow<Boolean> = recorder.tilting

    suspend fun bindCamera(owner: LifecycleOwner, previewView: PreviewView) {
        try {
            camera.bind(owner, previewView)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return _state.update { it.copy(message = "Camera could not start: ${e.message ?: e.javaClass.simpleName}") }
        }
        _state.update { it.copy(cameraWarning = camera.optics()?.let(::cameraWarning)) }
    }

    /** Frees the camera and its streams as soon as the recorder screen is left. */
    fun closeCamera() = camera.release()

    fun setLabel(label: ClipLabel) = _state.update { it.copy(label = label) }
    fun setSplit(split: ClipSplit) = _state.update { it.copy(split = split) }
    fun setScene(scene: String) = _state.update { it.copy(scene = scene) }
    fun setDevice(device: String) = _state.update { it.copy(device = device) }

    fun recordDataset() {
        val s = _state.value
        if (s.scene.isBlank() || s.device.isBlank()) return _state.update { it.copy(message = "Scene and device/screen name are required") }
        record(ClipRequest.Dataset(s.label, s.scene, s.device, s.split))
    }

    fun recordSanity(kind: SanityKind) = record(ClipRequest.Sanity(kind, _state.value.device.ifBlank { "unspecified" }))

    /** Manual stop; ignored before [minDurationS] so a clip always holds a complete sweep. */
    fun stop() {
        val s = _state.value
        if (s.recording && s.elapsedS >= minDurationS) recorder.stop()
    }

    fun delete(clipId: String) {
        recorder.delete(clipId)
        _state.update { it.copy(clips = store.list()) }
    }

    private fun record(request: ClipRequest) {
        if (_state.value.recording) return
        _state.update { it.copy(recording = true, elapsedS = 0.0, message = null) }
        val startedNs = System.nanoTime()
        val ticker = viewModelScope.launch {
            while (isActive) {
                _state.update { it.copy(elapsedS = (System.nanoTime() - startedNs) / 1e9) }
                delay(TICK_MS)
            }
        }
        viewModelScope.launch {
            val message = try {
                "Saved ${recorder.record(request).clipId} (%.1f s)".format(java.util.Locale.US, (System.nanoTime() - startedNs) / 1e9)
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            } finally {
                ticker.cancel()
            }
            _state.update { it.copy(recording = false, message = message, clips = store.list()) }
        }
    }

    private fun cameraWarning(optics: CameraOptics): String? {
        val equivalent = MainCameraCheck.equivalentFocalMm(optics.focalLengthMm, optics.sensorWidthMm, optics.sensorHeightMm)
        return MainCameraCheck.warning(optics.zoomRatio, equivalent) ?: VideoAspectCheck.warning(optics.videoWidth, optics.videoHeight)
    }

    override fun onCleared() = camera.release()

    private companion object {
        const val TICK_MS = 100L
    }
}
