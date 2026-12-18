package com.vixion.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceFramesTest {
    private val released = mutableListOf<String>()
    private fun selector(min: Double = 60.0) = EvidenceSelector<String>(min) { released += it }

    @Test fun keepsTheSharpestFrameOfEachProgressBandInSlideOrder() {
        val s = selector()
        s.offer(0.20, 100.0, 500) { "a-early" }
        s.offer(0.30, 150.0, 700) { "a-sharper" }
        s.offer(0.50, 90.0, 1500) { "b" }
        s.offer(0.70, 80.0, 2500) { "c-late" }
        s.offer(1.00, 70.0, 3000) { "c-worse" }
        val picks = s.take()
        assertEquals(listOf("a-sharper", "b", "c-late"), picks.map { it.frame })
        assertEquals(listOf(700L, 1500L, 2500L), picks.map { it.offsetMs })
        assertEquals(listOf("a-early"), released)
    }

    @Test fun ignoresBlurryFramesAndFramesBeforeTheSlideHasProgressed() {
        val s = selector(min = 60.0)
        s.offer(0.05, 500.0, 100) { error("too early to be captured") }
        s.offer(0.50, 59.9, 1000) { error("too blurry to be captured") }
        assertTrue(s.take().isEmpty())
    }

    @Test fun neverProducesAFrameThatDoesNotBeatTheCurrentBest() {
        val s = selector()
        s.offer(0.5, 100.0, 1000) { "best" }
        s.offer(0.5, 100.0, 1100) { error("a tie must not re-encode the frame") }
        assertEquals(listOf("best"), s.take().map { it.frame })
    }

    @Test fun takeEmptiesTheSelectorAndClearReleasesWhatIsLeft() {
        val s = selector()
        s.offer(0.5, 100.0, 1000) { "kept" }
        assertEquals(1, s.take().size)
        assertTrue(s.take().isEmpty())
        s.offer(0.9, 100.0, 2000) { "dropped" }
        s.clear()
        assertEquals(listOf("dropped"), released)
        assertTrue(s.take().isEmpty())
    }

    @Test fun atMostThreeFramesAreEverKept() {
        val s = selector()
        (0..100).forEach { s.offer(it / 100.0, 100.0 + it, it * 30L) { "f$it" } }
        assertEquals(EvidenceFrames.MAX_FRAMES, s.take().size)
    }

    @Test fun fitFallsBackToALowerQualityThenGivesUp() {
        val tried = mutableListOf<Int>()
        val fitted = EvidenceFrames.fit { q -> tried += q; ByteArray(if (q == 90) EvidenceFrames.MAX_FRAME_BYTES + 1 else 10) }
        assertEquals(10, fitted?.size)
        assertEquals(listOf(90, 70), tried)
        assertNull(EvidenceFrames.fit { ByteArray(EvidenceFrames.MAX_FRAME_BYTES + 1) })
    }
}
