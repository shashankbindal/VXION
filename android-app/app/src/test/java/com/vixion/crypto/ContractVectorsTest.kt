package com.vixion.crypto

import com.vixion.Contracts
import com.vixion.pipeline.EvidenceJpeg
import com.vixion.net.VerifyRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** The shared vectors in contracts/: backend-verifier's tests assert the same bytes from the Python side. */
class ContractVectorsTest {

    @Test fun canonicalJsonMatchesEveryPythonGoldenVector() {
        val vectors = Json.parseToJsonElement(Contracts.read(CANONICAL_VECTORS)).jsonObject.getValue("vectors").jsonArray
        assertTrue(vectors.size >= 20)
        for (vector in vectors.map { it.jsonObject }) {
            val input = vector.getValue("input").jsonPrimitive.content
            val bytes = CanonicalJson.encodeToBytes(Json.parseToJsonElement(input))
            assertEquals("canonical bytes of $input", vector.getValue("canonical_utf8_hex").jsonPrimitive.content, bytes.toHex())
            assertEquals("digest of $input", vector.getValue("sha256_hex").jsonPrimitive.content, MessageDigest.getInstance("SHA-256").digest(bytes).toHex())
        }
    }

    /**
     * Builds the exact /verify body the app sends (VixionApi encodes it with [payloadJson]) and signs the payload digest
     * the way AttestedSigner does (SHA256withECDSA over the 32-byte h). The Python test posts this body to the real
     * verifier with a certificate chain wrapped around [PUBLIC_KEY]. ECDSA is randomised, so the key and signature are
     * only re-created in regenerate mode; otherwise the stored signature is re-verified here.
     */
    @Test fun androidClaimVectorIsStableAndItsSignatureVerifies() = checkClaimVector(CLAIM_VECTOR, telemetry)

    /** Same claim with the developer-mode ground-truth label signed in; the unlabelled vector above proves it is absent otherwise. */
    @Test fun labelledAndroidClaimVectorIsStableAndItsSignatureVerifies() =
        checkClaimVector(
            LABELLED_CLAIM_VECTOR,
            telemetry.copy(
                claimId = "CLM-20261218-143005-7F3A",
                verdict = "INSUFFICIENT_EVIDENCE",
                signals = Signals(
                    null, 160.0, null, 64, "NONE", 12,
                    CaptureDiagnostics(
                        "DEGENERATE_HOMOGRAPHY",
                        CaptureCheck("HOMOGRAPHY_SANITY", "residual 160.0 px", "residual <= 100.0 px"),
                        3200, 54.0, 130.0, 4.0, "derotated_forward", 12, 100.0, Signals.round4(57.23456),
                    ),
                ),
                captureLabel = "screen_replay",
            ),
        )

    /** Extra evidence frames: their hashes are signed into the telemetry and the bytes ride along in the request. */
    @Test fun evidenceFramesClaimVectorIsStableAndItsSignatureVerifies() {
        val frames = listOf(EVIDENCE_JPEG_1 to 1200L, EVIDENCE_JPEG_2 to 2650L).map { (jpeg, offsetMs) -> EvidenceJpeg(jpeg, offsetMs) }
        checkClaimVector(
            EVIDENCE_CLAIM_VECTOR,
            telemetry.copy(claimId = "CLM-2026-8842", evidenceFrames = frames.map { EvidenceFrameRef.of(it.jpeg, it.offsetMs) }),
            frames,
        )
    }

    /** Claims without extra frames keep their exact bytes: the key is absent, never null or an empty list. */
    @Test fun evidenceFramesAreOmittedFromTelemetryWhenThereAreNone() {
        assertTrue("evidence_frames" !in telemetry.toJson())
        val withFrames = telemetry.copy(evidenceFrames = listOf(EvidenceFrameRef("ab".repeat(32), 900))).toJson()
        assertEquals("""[{"offset_ms":900,"sha256":"${"ab".repeat(32)}"}]""", CanonicalJson.encode(withFrames.getValue("evidence_frames")))
    }

    /** Claims signed before the compensated-movement field existed must keep their exact JSON: the key is absent, not null. */
    @Test fun compensatedHorizontalMovementIsOmittedWhenNotComputed() {
        val diagnostics = CaptureDiagnostics("OK", null, 3200, 54.0, 130.0, 4.0, "derotated_forward", 12, 100.0)
        val json = payloadJson.encodeToJsonElement(CaptureDiagnostics.serializer(), diagnostics).jsonObject
        assertTrue("observed_horizontal_px" in json && "compensated_horizontal_px" !in json)
    }

    private fun checkClaimVector(file: String, telemetry: Telemetry, evidence: List<EvidenceJpeg> = emptyList()) {
        val (publicKeyB64, signatureB64) = if (Contracts.regenerate) freshSignature(telemetry) else storedSignature(file)
        val telemetryJson = telemetry.toJson()
        val digest = PayloadHasher.digest(JPEG, telemetryJson)
        val request = VerifyRequest(
            claimId = telemetry.claimId,
            nonce = telemetry.nonce,
            verdict = telemetry.verdict,
            signals = telemetry.signals,
            device = telemetry.device,
            keyframeJpegB64 = Base64.getEncoder().encodeToString(JPEG),
            telemetry = telemetryJson,
            signatureB64 = signatureB64,
            attestationCertChainB64 = listOf(CHAIN_PLACEHOLDER),
            captureLabel = telemetry.captureLabel,
            evidenceFramesJpegB64 = evidence.takeIf { it.isNotEmpty() }?.map { Base64.getEncoder().encodeToString(it.jpeg) },
        )
        val vector = buildJsonObject {
            put("description", "Generated by android-app ContractVectorsTest; consumed by backend-verifier tests/test_contracts.py")
            put("verify_request_json", payloadJson.encodeToString(VerifyRequest.serializer(), request))
            put("chain_placeholder", CHAIN_PLACEHOLDER)
            put("canonical_telemetry_hex", CanonicalJson.encodeToBytes(telemetryJson).toHex())
            put("payload_digest_hex", digest.toHex())
            put(PUBLIC_KEY, publicKeyB64)
        }
        Contracts.assertGolden(file, pretty.encodeToString(JsonObject.serializer(), vector) + "\n")

        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyB64)))
        val verifier = Signature.getInstance("SHA256withECDSA").apply { initVerify(key); update(digest) }
        assertTrue(verifier.verify(Base64.getDecoder().decode(signatureB64)))
    }

    private fun storedSignature(file: String): Pair<String, String> {
        val stored = Json.parseToJsonElement(Contracts.read(file)).jsonObject
        val body = Json.parseToJsonElement(stored.getValue("verify_request_json").jsonPrimitive.content).jsonObject
        return stored.getValue(PUBLIC_KEY).jsonPrimitive.content to body.getValue("signature_b64").jsonPrimitive.content
    }

    private fun freshSignature(telemetry: Telemetry): Pair<String, String> {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val signer = Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(PayloadHasher.digest(JPEG, telemetry.toJson())) }
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(pair.public.encoded) to encoder.encodeToString(signer.sign())
    }

    private companion object {
        const val CANONICAL_VECTORS = "canonical_vectors.json"
        const val CLAIM_VECTOR = "android_claim_vector.json"
        const val LABELLED_CLAIM_VECTOR = "android_claim_vector_labelled.json"
        const val EVIDENCE_CLAIM_VECTOR = "android_claim_vector_frames.json"
        const val CHAIN_PLACEHOLDER = "CHAIN_PLACEHOLDER"
        const val PUBLIC_KEY = "public_key_spki_b64"

        val pretty = Json { prettyPrint = true }
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(64) { it.toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

        val EVIDENCE_JPEG_1 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(48) { (it * 3).toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val EVIDENCE_JPEG_2 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(52) { (it * 5 + 1).toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

        /** Values chosen to hit the risky encodings: rounding, a Kotlin "1.0E-4" token, a negative and non-ASCII text. */
        val telemetry = Telemetry(
            claimId = "CLM-2026-8841",
            nonce = "b7f9c2a1" + "0123456789abcdef".repeat(3) + "89abcdef",
            verdict = "CAPTURE_CHECKS_PASSED",
            signals = Signals(Signals.round4(-0.74123456), Signals.round4(0.0001), Signals.round4(12345.678949), 64, "ONNX_XNNPACK", 620),
            device = DeviceInfo("moto g86 power 5G — é", "15"),
        )

        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
