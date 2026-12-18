package com.vixion.pipeline

import android.os.Build
import android.util.Base64
import com.vixion.crypto.AttestedSigner
import com.vixion.crypto.DeviceInfo
import com.vixion.crypto.EvidenceFrameRef
import com.vixion.crypto.PayloadHasher
import com.vixion.crypto.Signals
import com.vixion.crypto.Telemetry
import com.vixion.net.ChallengeRequest
import com.vixion.net.VerifyOutcome
import com.vixion.net.VerifyRequest
import com.vixion.net.VixionApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An extra evidence frame: its JPEG and the milliseconds after the keyframe at which it was taken. */
class EvidenceJpeg(val jpeg: ByteArray, val offsetMs: Long)

/** What the signed claim contains: a verdict, its signals, the keyframe JPEG, optional extra frames and developer label. */
class ClaimPayload(
    val verdict: String,
    val signals: Signals,
    val keyframeJpeg: ByteArray,
    val captureLabel: CaptureLabel? = null,
    val evidenceFrames: List<EvidenceJpeg> = emptyList(),
)

/** Server-nonce flow: request challenge, bind the nonce into the signed telemetry, sign with Keystore, upload. */
class ClaimSubmitter(private val api: VixionApi, private val signer: AttestedSigner) {

    suspend fun submit(claimId: String, orderValueInr: Int, payload: ClaimPayload): VerifyOutcome {
        val challenge = api.requestChallenge(ChallengeRequest(claimId, orderValueInr))
        val device = DeviceInfo(model = Build.MODEL, osVersion = Build.VERSION.RELEASE)
        val telemetry = Telemetry(
            claimId = challenge.claimId,
            nonce = challenge.nonce,
            verdict = payload.verdict,
            signals = payload.signals,
            device = device,
            captureLabel = payload.captureLabel?.wireName,
            evidenceFrames = payload.evidenceFrames.takeIf { it.isNotEmpty() }?.map { EvidenceFrameRef.of(it.jpeg, it.offsetMs) },
        )
        val telemetryJson = telemetry.toJson()
        val signed = withContext(Dispatchers.Default) {
            signer.sign(challenge.nonce, PayloadHasher.digest(payload.keyframeJpeg, telemetryJson))
        }
        return api.verify(
            VerifyRequest(
                claimId = telemetry.claimId,
                nonce = telemetry.nonce,
                verdict = telemetry.verdict,
                signals = telemetry.signals,
                device = device,
                keyframeJpegB64 = Base64.encodeToString(payload.keyframeJpeg, Base64.NO_WRAP),
                telemetry = telemetryJson,
                signatureB64 = signed.signatureB64,
                attestationCertChainB64 = signed.certificateChainB64,
                captureLabel = telemetry.captureLabel,
                evidenceFramesJpegB64 = payload.evidenceFrames.takeIf { it.isNotEmpty() }
                    ?.map { Base64.encodeToString(it.jpeg, Base64.NO_WRAP) },
            ),
        )
    }
}
