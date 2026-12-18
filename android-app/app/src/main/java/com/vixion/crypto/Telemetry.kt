package com.vixion.crypto

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import java.security.MessageDigest
import kotlin.math.roundToLong

const val SCHEMA_VERSION = "1.0.0"

/** Measurements reported to the verifier. Null means "not computed" (e.g. the Accessible Fallback has no geometry). */
@Serializable
data class Signals(
    @SerialName("spearman_rho") val spearmanRho: Double?,
    @SerialName("roi_homography_residual") val roiHomographyResidual: Double?,
    @SerialName("depth_variance") val depthVariance: Double?,
    @SerialName("roi_keypoints") val roiKeypoints: Int,
    @SerialName("inference_backend") val inferenceBackend: String,
    @SerialName("latency_ms") val latencyMs: Long,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("capture_diagnostics") val captureDiagnostics: CaptureDiagnostics? = null,
) {
    companion object {
        /**
         * Rounds to 4 decimals so the signed JSON number text is identical on every JSON implementation. A non-finite
         * value (a diverged fit) has no JSON form and is reported as not computed rather than as a fake number.
         */
        fun round4(value: Double?): Double? = value?.takeIf { it.isFinite() }?.let { (it * 10_000).roundToLong() / 10_000.0 }
    }
}

/** Actual measurements and the device's deciding check, authenticated with the rest of the sweep. */
@Serializable
data class CaptureDiagnostics(
    @SerialName("assessment_reason") val assessmentReason: String?,
    @SerialName("deciding_check") val decidingCheck: CaptureCheck?,
    @SerialName("slide_ms") val slideMs: Long,
    @SerialName("observed_horizontal_px") val observedHorizontalPx: Double?,
    @SerialName("translation_px") val translationPx: Double?,
    @SerialName("gyro_rotation_deg") val gyroRotationDeg: Double?,
    @SerialName("roi_fit_method") val roiFitMethod: String?,
    @SerialName("roi_inliers") val roiInliers: Int?,
    @SerialName("residual_limit_px") val residualLimitPx: Double,
    /**
     * Sideways movement of the item after the gyro rotation is removed (the number behind the on-screen progress and the
     * 60 px target). Unlike [observedHorizontalPx] it is not cancelled by swinging the phone around the item. Omitted
     * when not computed, so claims signed before this field existed keep their exact bytes.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("compensated_horizontal_px") val compensatedHorizontalPx: Double? = null,
)

/** A signed reference to one extra evidence frame: the digest of its JPEG and when it was taken after the keyframe. */
@Serializable
data class EvidenceFrameRef(val sha256: String, @SerialName("offset_ms") val offsetMs: Long) {
    companion object {
        fun of(jpeg: ByteArray, offsetMs: Long) = EvidenceFrameRef(sha256Hex(jpeg), offsetMs)

        fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

@Serializable
data class CaptureCheck(val id: String, val measured: String, val required: String)

@Serializable
data class DeviceInfo(val model: String, @SerialName("os_version") val osVersion: String)

/** The assessment document that is hashed and signed together with the keyframe JPEG. */
@Serializable
data class Telemetry(
    @SerialName("schema_version") val schemaVersion: String = SCHEMA_VERSION,
    @SerialName("claim_id") val claimId: String,
    val nonce: String,
    val verdict: String,
    val signals: Signals,
    val device: DeviceInfo,
    /** Developer-mode ground-truth label; omitted from the JSON (not null) in the normal flow. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("capture_label") val captureLabel: String? = null,
    /**
     * Hashes and time offsets of up to 3 extra frames from the same sweep, in upload order. Omitted when there are none,
     * so claims without them keep their exact bytes; never an empty list.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("evidence_frames") val evidenceFrames: List<EvidenceFrameRef>? = null,
) {
    fun toJson(): JsonObject = payloadJson.encodeToJsonElement(this) as JsonObject
}

/** Explicit nulls keep "not computed" signals visible to the verifier instead of silently dropping keys. */
val payloadJson = Json { encodeDefaults = true; explicitNulls = true; ignoreUnknownKeys = true }

/** h = SHA-256(JPEG || canonical_JSON(telemetry)), the 32-byte value the device key signs. */
object PayloadHasher {
    fun digest(jpeg: ByteArray, telemetry: JsonObject): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update(jpeg)
        sha.update(CanonicalJson.encodeToBytes(telemetry))
        return sha.digest()
    }
}
