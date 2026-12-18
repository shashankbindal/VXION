package com.vixion.crypto

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Canonical JSON used for hashing: object keys sorted by code point, no whitespace, UTF-8, non-ASCII left unescaped.
 * This is byte-for-byte what the verifier computes with Python's
 * `json.dumps(json.loads(text), sort_keys=True, separators=(",", ":"), ensure_ascii=False)`: floats are written as
 * Python's `repr` (shortest round-trip digits, exponent form below 1e-4 and from 1e16, sign of -0.0 kept) and integers
 * as Python's `int` text. Non-finite numbers are rejected because JSON cannot carry them.
 * Golden vectors shared with the backend live in `contracts/canonical_vectors.json`.
 */
object CanonicalJson {

    fun encode(element: JsonElement): String = StringBuilder().also { write(element, it) }.toString()

    fun encodeToBytes(element: JsonElement): ByteArray = encode(element).toByteArray(Charsets.UTF_8)

    private fun write(element: JsonElement, out: StringBuilder) {
        when (element) {
            is JsonNull -> out.append("null")
            is JsonPrimitive -> writePrimitive(element, out)
            is JsonArray -> {
                out.append('[')
                element.forEachIndexed { i, item -> if (i > 0) out.append(','); write(item, out) }
                out.append(']')
            }
            is JsonObject -> {
                out.append('{')
                element.keys.sortedWith(::compareCodePoints).forEachIndexed { i, key ->
                    if (i > 0) out.append(',')
                    writeString(key, out)
                    out.append(':')
                    write(element.getValue(key), out)
                }
                out.append('}')
            }
        }
    }

    private fun writePrimitive(primitive: JsonPrimitive, out: StringBuilder) {
        when {
            primitive.isString -> writeString(primitive.content, out)
            primitive.content == "true" || primitive.content == "false" -> out.append(primitive.content)
            isFloat(primitive.content) -> out.append(pythonFloatRepr(primitive.content.toDouble()))
            else -> out.append(BigInteger(primitive.content).toString())
        }
    }

    private fun isFloat(token: String) = token.any { it == '.' || it == 'e' || it == 'E' }

    /** Python's `repr(float)`: the shortest digits that round-trip, in fixed notation when -4 < exponent <= 16. */
    internal fun pythonFloatRepr(value: Double): String {
        require(value.isFinite()) { "JSON cannot carry $value" }
        if (value == 0.0) return if (1.0 / value < 0) "-0.0" else "0.0"
        val exact = BigDecimal(value)
        val shortest = (1..MAX_SIGNIFICANT_DIGITS).asSequence()
            .map { exact.round(MathContext(it, RoundingMode.HALF_EVEN)) }
            .first { it.toDouble() == value }
            .stripTrailingZeros()
        val digits = shortest.unscaledValue().abs().toString()
        val pointPosition = digits.length - shortest.scale() // value = 0.digits x 10^pointPosition
        val sign = if (value < 0) "-" else ""
        val body = when {
            pointPosition <= -4 || pointPosition > 16 -> {
                val mantissa = if (digits.length == 1) digits else digits[0] + "." + digits.substring(1)
                val exponent = pointPosition - 1
                mantissa + "e" + (if (exponent < 0) "-" else "+") + kotlin.math.abs(exponent).toString().padStart(2, '0')
            }
            pointPosition <= 0 -> "0." + "0".repeat(-pointPosition) + digits
            pointPosition >= digits.length -> digits + "0".repeat(pointPosition - digits.length) + ".0"
            else -> digits.substring(0, pointPosition) + "." + digits.substring(pointPosition)
        }
        return sign + body
    }

    /** Python sorts str keys by code point; String.compareTo compares UTF-16 units, which differs above U+FFFF. */
    private fun compareCodePoints(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a.codePointAt(i)
            val cb = b.codePointAt(j)
            if (ca != cb) return ca.compareTo(cb)
            i += Character.charCount(ca)
            j += Character.charCount(cb)
        }
        return (i < a.length).compareTo(j < b.length)
    }

    private fun writeString(value: String, out: StringBuilder) {
        out.append('"')
        for (c in value) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c < ' ' -> out.append("\\u%04x".format(c.code))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    private const val MAX_SIGNIFICANT_DIGITS = 17
}
