package com.vixion.recorder

import com.vixion.geometry.AnalysisFrame
import com.vixion.geometry.CameraIntrinsics
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.PI

/** CaptureResult stabilisation values seen while recording. Null sets mean the device never reported the key. */
data class StabilizationObservation(val videoModes: Set<Int>, val opticalModes: Set<Int>)

data class StabilizationStatus(val observation: StabilizationObservation?, val honoured: Boolean?, val warning: StabilizationWarning?)

enum class StabilizationWarning { VIDEO_STABILIZATION_ON, OPTICAL_STABILIZATION_ON, NOT_YET_OBSERVED }

/** Decides whether the device actually honoured the request to switch stabilisation off. */
object StabilizationReport {
    private const val VIDEO_OFF = 0 // CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
    private const val OPTICAL_OFF = 0 // CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF

    fun evaluate(observation: StabilizationObservation?): StabilizationStatus {
        if (observation == null || (observation.videoModes.isEmpty() && observation.opticalModes.isEmpty())) {
            return StabilizationStatus(observation, null, StabilizationWarning.NOT_YET_OBSERVED)
        }
        val warning = when {
            observation.videoModes.any { it != VIDEO_OFF } -> StabilizationWarning.VIDEO_STABILIZATION_ON
            observation.opticalModes.any { it != OPTICAL_OFF } -> StabilizationWarning.OPTICAL_STABILIZATION_ON
            else -> null
        }
        return StabilizationStatus(observation, warning == null, warning)
    }
}

/** Judges whether the bound camera looks like the main 1x rear camera, from its optics. */
object MainCameraCheck {
    private const val FULL_FRAME_DIAGONAL_MM = 43.27
    private val MAIN_EQUIVALENT_MM = 20.0..35.0

    /** 35 mm-equivalent focal length from the physical focal length and sensor size. */
    fun equivalentFocalMm(focalLengthMm: Double, sensorWidthMm: Double, sensorHeightMm: Double): Double =
        focalLengthMm * FULL_FRAME_DIAGONAL_MM / hypot(sensorWidthMm, sensorHeightMm)

    /** Null when the camera looks like the main 1x lens, otherwise a human-readable reason. */
    fun warning(zoomRatio: Float, equivalentMm: Double): String? = when {
        zoomRatio != 1f -> "zoom ratio is $zoomRatio, not 1x"
        equivalentMm !in MAIN_EQUIVALENT_MM -> "equivalent focal length %.1f mm is outside the usual main-camera range (20-35 mm)".format(equivalentMm)
        else -> null
    }
}

/** Judges whether the recorded video shows the same sensor area as the app's 4:3 analysis frame. */
object VideoAspectCheck {
    /** Null when the video is 4:3 (or its size is not known yet), otherwise a human-readable reason. */
    fun warning(videoWidth: Int, videoHeight: Int): String? = when {
        videoWidth <= 0 || videoHeight <= 0 -> null
        AnalysisFrame.hasAnalysisAspect(videoWidth, videoHeight) -> null
        else -> "video is ${videoWidth}x$videoHeight, not 4:3: it crops the sensor, so the Python extractor will refuse these clips"
    }
}

/** Horizontal field of view of a portrait video frame, from physical optics. */
object FieldOfView {
    /**
     * The app's own pinhole model ([CameraIntrinsics.fromPhysical]: the frame's long side spans the sensor's long
     * side), so the value describes the app's analysis frame exactly when the video has its 4:3 aspect. Returns
     * degrees, or null for invalid inputs.
     */
    fun portraitHorizontalDeg(focalLengthMm: Double, sensorLongSideMm: Double, videoLongPx: Int, videoShortPx: Int): Double? {
        if (focalLengthMm <= 0 || sensorLongSideMm <= 0 || videoLongPx <= 0 || videoShortPx <= 0) return null
        val k = CameraIntrinsics.fromPhysical(focalLengthMm, sensorLongSideMm, videoShortPx, videoLongPx)
        return 2 * atan(videoShortPx / (2 * k.fx)) * 180 / PI
    }
}
