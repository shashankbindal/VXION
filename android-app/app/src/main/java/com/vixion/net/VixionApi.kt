package com.vixion.net

import com.vixion.crypto.DeviceInfo
import com.vixion.crypto.SCHEMA_VERSION
import com.vixion.crypto.Signals
import com.vixion.crypto.payloadJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

@Serializable
data class ChallengeRequest(
    @SerialName("claim_id") val claimId: String,
    @SerialName("order_value_inr") val orderValueInr: Int,
)

@Serializable
data class ChallengeResponse(
    @SerialName("claim_id") val claimId: String,
    val nonce: String,
    @SerialName("expires_at_utc") val expiresAtUtc: String,
)

/** Body of POST /api/v1/verify. [telemetry] is the exact object that was canonicalised, hashed and signed. */
@Serializable
data class VerifyRequest(
    @SerialName("schema_version") val schemaVersion: String = SCHEMA_VERSION,
    @SerialName("claim_id") val claimId: String,
    val nonce: String,
    val verdict: String,
    val signals: Signals,
    val device: DeviceInfo,
    @SerialName("keyframe_jpeg_b64") val keyframeJpegB64: String,
    val telemetry: JsonObject,
    @SerialName("signature_b64") val signatureB64: String,
    @SerialName("attestation_cert_chain_b64") val attestationCertChainB64: List<String>,
    /** Must equal the signed telemetry's capture_label; omitted entirely when there is none. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("capture_label") val captureLabel: String? = null,
    /** Base64 JPEGs whose SHA-256 hashes are signed in telemetry.evidence_frames; omitted when there are none. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("evidence_frames_jpeg_b64") val evidenceFramesJpegB64: List<String>? = null,
)

/** The verifier's raw answer; its response schema is owned by the backend, so the app only reports it. */
data class VerifyOutcome(val httpStatus: Int, val body: String) {
    val accepted: Boolean get() = httpStatus in 200..299
}

class ApiException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Minimal JSON-over-HTTP client on java.net; [baseUrl] is read per call so the in-app setting takes effect at once. */
class VixionApi(private val baseUrl: () -> String) {

    suspend fun requestChallenge(request: ChallengeRequest): ChallengeResponse {
        val (status, body) = post("/api/v1/challenge", payloadJson.encodeToString(request))
        if (status !in 200..299) throw ApiException("Challenge refused (HTTP $status): ${body.take(ERROR_BODY_LIMIT)}")
        val challenge = payloadJson.decodeFromString<ChallengeResponse>(body)
        if (challenge.claimId != request.claimId) throw ApiException("Challenge returned an unexpected claim ID")
        return challenge
    }

    suspend fun verify(request: VerifyRequest): VerifyOutcome {
        val (status, body) = post("/api/v1/verify", payloadJson.encodeToString(request))
        return VerifyOutcome(status, body)
    }

    private suspend fun post(path: String, json: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        val connection = URL(baseUrl().trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            status to (stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "")
        } catch (e: IOException) {
            throw ApiException("Cannot reach verifier at ${baseUrl()}: ${e.message}", e)
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000
        const val ERROR_BODY_LIMIT = 200
    }
}
