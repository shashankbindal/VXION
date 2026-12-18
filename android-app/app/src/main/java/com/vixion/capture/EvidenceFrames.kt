package com.vixion.capture

/**
 * Extra frames from the same sweep, uploaded so a human reviewer can see the item from other viewpoints. They are the
 * 480x640 analysis frames (the camera's analysis stream; a full-resolution still is not available during the sweep),
 * so they carry less detail than a photo. Their SHA-256 hashes are signed into the telemetry. Limits mirror
 * backend-verifier `schemas.MAX_EVIDENCE_FRAMES` / `MAX_EVIDENCE_FRAME_BYTES`.
 */
object EvidenceFrames {
    const val MAX_FRAMES = 3
    const val MAX_FRAME_BYTES = 512 * 1024

    /** Share of the slide target at which each of the three picks starts: early, middle and late in the slide. */
    val PROGRESS_FLOORS = doubleArrayOf(0.15, 0.40, 0.65)

    /** JPEG qualities tried in order; a frame still over [MAX_FRAME_BYTES] after the last is left out. */
    val QUALITIES = intArrayOf(90, 70)

    /** The first encoding within the size cap, or null when none fits. [encode] is called with each quality in turn. */
    fun fit(encode: (quality: Int) -> ByteArray): ByteArray? =
        QUALITIES.asSequence().map(encode).firstOrNull { it.size <= MAX_FRAME_BYTES }
}

/** An evidence frame and the time since the keyframe at which it was captured. */
class EvidenceCandidate<T>(val frame: T, val offsetMs: Long, val sharpness: Double)

/**
 * Keeps the sharpest frame (by Laplacian variance) in each slide-progress band, so the picks are spread over the
 * slide. The frame itself is only produced ([offer]'s `capture`) when it beats the band's current best.
 */
class EvidenceSelector<T>(private val minSharpness: Double, private val release: (T) -> Unit) {
    private val best = arrayOfNulls<EvidenceCandidate<T>>(EvidenceFrames.PROGRESS_FLOORS.size)

    fun offer(progress: Double, sharpness: Double, offsetMs: Long, capture: () -> T) {
        val band = EvidenceFrames.PROGRESS_FLOORS.indexOfLast { progress >= it }
        if (band < 0 || sharpness < minSharpness) return
        val current = best[band]
        if (current != null && current.sharpness >= sharpness) return
        best[band] = EvidenceCandidate(capture(), offsetMs, sharpness)
        current?.let { release(it.frame) }
    }

    /** The picks in slide order. Ownership passes to the caller; the selector is emptied. */
    fun take(): List<EvidenceCandidate<T>> = best.filterNotNull().also { best.fill(null) }

    fun clear() = take().forEach { release(it.frame) }
}
