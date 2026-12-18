package com.vixion.pipeline

import java.util.UUID
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Developer-mode ground truth for a capture, signed into the telemetry as `capture_label` so evaluation data cannot be
 * relabelled after the fact. Never sent from the normal flow. [wireName] must match backend-verifier `CaptureLabel`.
 */
enum class CaptureLabel(val wireName: String) {
    REAL("real"),
    SCREEN_REPLAY("screen_replay"),
    PRINT_REPLAY("print_replay"),
    FLAT_LEGIT("flat_legit"),
    UNLABELED("unlabeled"),
}

/** The claim one sweep is submitted under: fixed when the sweep starts, shown on the result screen, sent unchanged. */
data class ClaimAttempt(val claimId: String, val captureLabel: CaptureLabel?)

object ClaimIds {
    /** Characters and length the verifier accepts for claim_id (backend-verifier schemas.ClaimId). */
    private val ALLOWED = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

    /** A UUID supplies uniqueness even for sweeps started in the same second or after an app restart. */
    fun generate(now: LocalDateTime = LocalDateTime.now(), uuid: UUID = UUID.randomUUID()): String =
        "CLM-%s-%s".format(Locale.US, now.format(STAMP), uuid.toString().replace("-", ""))

    fun isValid(id: String): Boolean = ALLOWED.matches(id)

    /**
     * The id for the next sweep: the developer override when developer mode is on and the override is non-blank,
     * otherwise a freshly generated one. Returns null for an invalid override so the caller can refuse to start.
     */
    fun forNextSweep(developerMode: Boolean, override: String, fresh: () -> String = { generate() }): String? {
        val manual = override.trim()
        if (!developerMode || manual.isEmpty()) return fresh()
        return manual.takeIf(::isValid)
    }
}
