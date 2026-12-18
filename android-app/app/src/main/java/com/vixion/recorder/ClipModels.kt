package com.vixion.recorder

/** Dataset class of a calibration clip; the wire value is what the Python extractor expects in `label`. */
enum class ClipLabel(val wire: String) { REAL("real"), REPLAY("replay") }

enum class ClipSplit(val wire: String) { CALIBRATION("calibration"), TEST("test") }

/** Sanity clips check the gyro sign convention and translation gate; they never enter the metrics manifest. */
enum class SanityKind(val wire: String) { ROTATION_ONLY("rotation"), STATIC("static") }

/** What the developer typed before recording. */
sealed interface ClipRequest {
    val device: String

    data class Dataset(val label: ClipLabel, val scene: String, override val device: String, val split: ClipSplit) : ClipRequest
    data class Sanity(val kind: SanityKind, override val device: String) : ClipRequest
}

/** A clip as listed in a manifest. [gyro] is empty when no gyro CSV exists. */
data class ClipRecord(val clipId: String, val video: String, val gyro: String, val isSanity: Boolean, val summary: String)
