package com.vixion.recorder

import com.vixion.crypto.payloadJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** Static camera optics for the whole session, plus what was observed for each clip. */
class CameraOptics(
    val cameraId: String,
    val focalLengthMm: Double,
    val sensorWidthMm: Double,
    val sensorHeightMm: Double,
    /** LENS_INTRINSIC_CALIBRATION [fx, fy, cx, cy, s] in active-array pixels, when the device reports it. */
    val intrinsicCalibration: List<Double>?,
    val activeArrayWidth: Int,
    val activeArrayHeight: Int,
    val timestampSource: String,
    val zoomRatio: Float,
    val videoWidth: Int,
    val videoHeight: Int,
)

/** What happened while one clip was recorded. */
class ClipObservation(
    val stabilization: StabilizationStatus,
    val alignmentMethod: String,
    val tiltGateViolationFraction: Double,
    val gyroRows: Int,
)

/** Builds and merges `clips/camera_info.json` so the Python side can replace its 65-degree FOV placeholder. */
object CameraInfoFile {
    const val NAME = "camera_info.json"

    fun camera(optics: CameraOptics, deviceModel: String, androidRelease: String): JsonObject {
        val long = maxOf(optics.sensorWidthMm, optics.sensorHeightMm)
        val equivalent = MainCameraCheck.equivalentFocalMm(optics.focalLengthMm, optics.sensorWidthMm, optics.sensorHeightMm)
        val videoLong = maxOf(optics.videoWidth, optics.videoHeight)
        val videoShort = minOf(optics.videoWidth, optics.videoHeight)
        return buildJsonObject {
            put("device_model", deviceModel)
            put("android_release", androidRelease)
            put("camera_id", optics.cameraId)
            put("zoom_ratio", optics.zoomRatio.toDouble())
            put("focal_length_mm", optics.focalLengthMm)
            put("equivalent_focal_length_35mm", equivalent)
            put("sensor_physical_size_mm", JsonArray(listOf(JsonPrimitive(optics.sensorWidthMm), JsonPrimitive(optics.sensorHeightMm))))
            put("active_array_size_px", JsonArray(listOf(JsonPrimitive(optics.activeArrayWidth), JsonPrimitive(optics.activeArrayHeight))))
            put("lens_intrinsic_calibration", optics.intrinsicCalibration?.let { values -> JsonArray(values.map(::JsonPrimitive)) } ?: JsonNull)
            put("video_size_px", JsonArray(listOf(JsonPrimitive(optics.videoWidth), JsonPrimitive(optics.videoHeight))))
            put("hfov_portrait_deg", FieldOfView.portraitHorizontalDeg(optics.focalLengthMm, long, videoLong, videoShort)?.let(::JsonPrimitive) ?: JsonNull)
            put("hfov_assumption", "app pinhole model: frame long side spans the sensor long side; equals the app's analysis frame only for 4:3 video; verify against lens_intrinsic_calibration")
            put("timestamp_source", optics.timestampSource)
            put("main_camera_warning", MainCameraCheck.warning(optics.zoomRatio, equivalent)?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    fun clip(observation: ClipObservation): JsonObject = buildJsonObject {
        val s = observation.stabilization
        put("stabilization_off_honoured", s.honoured?.let(::JsonPrimitive) ?: JsonNull)
        put("stabilization_warning", s.warning?.name?.let(::JsonPrimitive) ?: JsonNull)
        put("video_stabilization_modes_observed", JsonArray(s.observation?.videoModes.orEmpty().sorted().map(::JsonPrimitive)))
        put("optical_stabilization_modes_observed", JsonArray(s.observation?.opticalModes.orEmpty().sorted().map(::JsonPrimitive)))
        put("gyro_alignment", observation.alignmentMethod)
        put("gyro_rows", observation.gyroRows)
        put("tilt_gate_violation_fraction", observation.tiltGateViolationFraction)
    }

    /** Replaces the camera block, keeps every previous clip entry, and sets/overwrites [clipId]'s entry. */
    fun merge(existing: JsonObject?, camera: JsonObject, clipId: String, clip: JsonObject): JsonObject {
        val previous = (existing?.get("clips") as? JsonObject).orEmpty()
        return JsonObject(mapOf("camera" to camera, "clips" to JsonObject(previous + (clipId to clip))))
    }

    /** Drops [clipId]'s entry (used when a clip is deleted). */
    fun without(existing: JsonObject, clipId: String): JsonObject {
        val clips = (existing["clips"] as? JsonObject).orEmpty()
        return JsonObject(existing + ("clips" to JsonObject(clips - clipId)))
    }

    fun read(file: File): JsonObject? =
        if (file.exists()) runCatching { payloadJson.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() else null

    fun write(file: File, content: JsonObject) = file.writeText(payloadJson.encodeToString(JsonObject.serializer(), content))
}
