package com.vixion.pipeline

import com.vixion.crypto.DeviceInfo
import com.vixion.crypto.Signals
import com.vixion.crypto.Telemetry
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.util.UUID

class ClaimAttemptTest {

    @Test fun generatedIdHasTimestampAndSuffixAndIsAcceptedByTheVerifier() {
        val id = ClaimIds.generate(
            LocalDateTime.of(2026, 12, 18, 14, 30, 5), UUID.fromString("7f3a0000-0000-4000-8000-000000000001"),
        )
        assertEquals("CLM-20261218-143005-7f3a0000000040008000000000000001", id)
        assertTrue(ClaimIds.isValid(id))
    }

    @Test fun everySweepGetsAFreshId() {
        val ids = (1..200).map { ClaimIds.forNextSweep(developerMode = false, override = "") }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test fun overrideIsIgnoredOutsideDeveloperMode() {
        val id = ClaimIds.forNextSweep(developerMode = false, override = "202") { "CLM-GEN" }
        assertEquals("CLM-GEN", id)
    }

    @Test fun developerOverrideIsUsedVerbatimWhenValid() {
        assertEquals("202", ClaimIds.forNextSweep(developerMode = true, override = " 202 ") { "CLM-GEN" })
        assertEquals("CLM-GEN", ClaimIds.forNextSweep(developerMode = true, override = "  ") { "CLM-GEN" })
    }

    @Test fun invalidOverrideIsRefused() {
        assertNull(ClaimIds.forNextSweep(developerMode = true, override = "has space") { "CLM-GEN" })
        assertNull(ClaimIds.forNextSweep(developerMode = true, override = "x".repeat(65)) { "CLM-GEN" })
        assertFalse(ClaimIds.isValid(""))
    }

    @Test fun labelWireNamesMatchTheVerifierEnum() {
        assertEquals(listOf("real", "screen_replay", "print_replay", "flat_legit", "unlabeled"), CaptureLabel.entries.map { it.wireName })
    }

    private fun telemetry(label: String?) = Telemetry(
        claimId = "CLM-1", nonce = "ab".repeat(32), verdict = "INSUFFICIENT_EVIDENCE",
        signals = Signals(null, null, null, 0, "NONE", 1), device = DeviceInfo("m", "16"), captureLabel = label,
    )

    @Test fun labelIsAbsentFromTheSignedTelemetryUnlessSet() {
        assertFalse("capture_label" in telemetry(null).toJson())
        assertEquals("screen_replay", telemetry("screen_replay").toJson().getValue("capture_label").jsonPrimitive.content)
        assertNotEquals(telemetry(null).toJson(), telemetry("real").toJson())
    }

    @Test fun nonFiniteSignalIsReportedAsNotComputed() {
        assertNull(Signals.round4(Double.NaN))
        assertNull(Signals.round4(Double.POSITIVE_INFINITY))
        assertEquals(2776.8892, Signals.round4(2776.88924)!!, 0.0)
    }
}
