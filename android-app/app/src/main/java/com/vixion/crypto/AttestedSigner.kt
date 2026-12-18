package com.vixion.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/** Signature plus the key-attestation chain (leaf first) that lets the backend verify the key lives in hardware. */
class SignedDigest(val signatureB64: String, val certificateChainB64: List<String>, val strongBox: Boolean)

/**
 * Android Keystore EC P-256 signing. A fresh key is generated per claim with the server nonce as the attestation
 * challenge, so the attestation certificate proves the key was created for exactly that challenge. The challenge is the
 * nonce's raw bytes (hex-decoded). Each claim gets its own random alias, so concurrent or overlapping claims can never
 * sign with, or delete, each other's key; the entry is deleted right after signing, including when signing fails.
 */
class AttestedSigner {

    fun sign(nonceHex: String, digest: ByteArray): SignedDigest {
        val challenge = hexToBytes(nonceHex)
        val alias = "$KEY_ALIAS_PREFIX${UUID.randomUUID()}"
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        try {
            val (keyPair, strongBox) = try {
                generate(alias, challenge, strongBox = true) to true
            } catch (_: StrongBoxUnavailableException) {
                generate(alias, challenge, strongBox = false) to false
            }
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(keyPair.private)
            signer.update(digest)
            val chain = keyStore.getCertificateChain(alias).map { Base64.encodeToString(it.encoded, Base64.NO_WRAP) }
            return SignedDigest(Base64.encodeToString(signer.sign(), Base64.NO_WRAP), chain, strongBox)
        } finally {
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        }
    }

    private fun generate(alias: String, challenge: ByteArray, strongBox: Boolean): KeyPair {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge)
            .setIsStrongBoxBacked(strongBox)
            .build()
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        generator.initialize(spec)
        return generator.generateKeyPair()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS_PREFIX = "vixion_claim_"
    }
}

/** Decodes a hex string; throws IllegalArgumentException on malformed input. */
fun hexToBytes(hex: String): ByteArray {
    require(hex.length % 2 == 0 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) { "invalid hex" }
    return ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
