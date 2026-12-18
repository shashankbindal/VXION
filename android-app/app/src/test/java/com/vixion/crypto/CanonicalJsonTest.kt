package com.vixion.crypto

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CanonicalJsonTest {
    private fun canon(json: String) = CanonicalJson.encode(Json.parseToJsonElement(json))

    @Test fun keysAreSortedRecursivelyAndWhitespaceRemoved() =
        assertEquals("""{"a":{"x":1,"y":2},"b":[3,{"c":null,"d":true}]}""", canon("""{ "b": [3, {"d": true, "c": null}], "a": {"y": 2, "x": 1} }"""))

    @Test fun floatsUsePythonReprStyle() {
        assertEquals("""{"v":5.0}""", canon("""{"v":5.0}"""))
        assertEquals("""{"v":0.74}""", canon("""{"v":0.7400}"""))
        assertEquals("""{"v":0.0001}""", canon("""{"v":1.0E-4}"""))
        assertEquals("""{"v":-0.0}""", canon("""{"v":-0.0}"""))
        assertEquals("""{"v":1e-05}""", canon("""{"v":1.0E-5}"""))
        assertEquals("""{"v":1e+16}""", canon("""{"v":1.0E16}"""))
        assertEquals("""{"v":10000000.0}""", canon("""{"v":1.0E7}"""))
    }

    @Test fun integersStayIntegers() = assertEquals("""{"n":620}""", canon("""{"n":620}"""))

    @Test fun nonAsciiIsNotEscapedAndControlCharsAre() =
        assertEquals("{\"k\":\"é\\u0001\\n\\\"\\\\\"}", canon("{\"k\":\"é\\u0001\\n\\\"\\\\\"}"))

    @Test fun outputIsUtf8Bytes() =
        assertEquals(listOf<Byte>(0x7b, 0x22, 0x6b, 0x22, 0x3a, 0x22, 0xc3.toByte(), 0xa9.toByte(), 0x22, 0x7d), CanonicalJson.encodeToBytes(Json.parseToJsonElement("""{"k":"é"}""")).toList())

    @Test fun keyOrderOfInputDoesNotChangeOutput() =
        assertEquals(canon("""{"a":1,"b":2}"""), canon("""{"b":2,"a":1}"""))
}

class TelemetryTest {
    private val telemetry = Telemetry(
        claimId = "CLM-2026-8841",
        nonce = "b7f9c2a1",
        verdict = "CAPTURE_CHECKS_PASSED",
        signals = Signals(0.74, 4.82, 0.19, 64, "ONNX_CPU", 620),
        device = DeviceInfo("Android Test Device", "15"),
    )

    @Test fun canonicalTelemetryMatchesContractShape() {
        val expected = """{"claim_id":"CLM-2026-8841","device":{"model":"Android Test Device","os_version":"15"},""" +
            """"nonce":"b7f9c2a1","schema_version":"1.0.0","signals":{"depth_variance":0.19,"inference_backend":"ONNX_CPU",""" +
            """"latency_ms":620,"roi_homography_residual":4.82,"roi_keypoints":64,"spearman_rho":0.74},"verdict":"CAPTURE_CHECKS_PASSED"}"""
        assertEquals(expected, CanonicalJson.encode(telemetry.toJson()))
    }

    @Test fun notComputedSignalsStayVisibleAsNull() {
        val fallback = telemetry.copy(signals = Signals(null, null, null, 0, "NONE", 12), verdict = "ACCESSIBLE_FALLBACK")
        val text = CanonicalJson.encode(fallback.toJson())
        assertEquals(true, text.contains(""""spearman_rho":null"""))
    }

    @Test fun round4MakesNumbersStable() {
        assertEquals(0.7412, Signals.round4(0.74123456)!!, 0.0)
        assertEquals(null, Signals.round4(null))
    }

    @Test fun digestIsSha256OfJpegThenCanonicalJson() {
        val jpeg = byteArrayOf(1, 2, 3)
        val json = telemetry.toJson()
        val manual = java.security.MessageDigest.getInstance("SHA-256").digest(jpeg + CanonicalJson.encodeToBytes(json))
        assertEquals(manual.toList(), PayloadHasher.digest(jpeg, json).toList())
    }

    @Test fun flippingOneTelemetryByteChangesTheDigest() {
        val jpeg = byteArrayOf(9, 9, 9)
        val tampered = telemetry.copy(signals = telemetry.signals.copy(latencyMs = 621))
        assertNotEquals(PayloadHasher.digest(jpeg, telemetry.toJson()).toList(), PayloadHasher.digest(jpeg, tampered.toJson()).toList())
    }

    @Test fun flippingOneJpegByteChangesTheDigest() {
        val json = telemetry.toJson()
        assertNotEquals(PayloadHasher.digest(byteArrayOf(1, 2, 3), json).toList(), PayloadHasher.digest(byteArrayOf(1, 2, 4), json).toList())
    }

    @Test fun hexDecoding() {
        assertEquals(listOf<Byte>(0x0f, 0xa0.toByte()), hexToBytes("0fA0").toList())
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { hexToBytes("abc") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { hexToBytes("zz") }
    }
}
