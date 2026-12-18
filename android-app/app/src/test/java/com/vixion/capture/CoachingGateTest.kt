package com.vixion.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachingGateTest {
    private val config = CaptureConfig()
    private fun eval(
        angular: Double = 0.0, flow: Double? = 0.5, blur: Double = 500.0, luma: Double = 120.0, margin: Double? = null, pace: SlidePace? = null,
        rotation: Double? = null,
    ) = CoachingGate.evaluate(GateInput(angular, flow, blur, luma, margin, rotation, pace), config)

    @Test fun steadySharpSlideIsGood() = assertEquals(Coaching.GOOD, eval())
    @Test fun tiltingTriggersDontTilt() = assertEquals(Coaching.DONT_TILT, eval(angular = config.maxAngularSpeedRadPerS + 0.1))
    @Test fun fastSlideTriggersMoveSlower() = assertEquals(Coaching.MOVE_SLOWER, eval(flow = config.maxFlowRoiWidthsPerS + 1))
    @Test fun lowLaplacianVarianceIsBlurry() = assertEquals(Coaching.TOO_BLURRY, eval(blur = 1.0))
    @Test fun tiltOutranksSpeedAndBlur() = assertEquals(Coaching.DONT_TILT, eval(angular = 5.0, flow = 99.0, blur = 0.0))
    @Test fun missingFlowIsNotTooFast() = assertEquals(Coaching.GOOD, eval(flow = null))

    @Test fun darkSceneIsToldApartFromBlur() {
        assertEquals(Coaching.TOO_DARK, eval(luma = config.minMeanLuma - 1, blur = 1.0))
        assertEquals(Coaching.GOOD, eval(luma = config.minMeanLuma))
    }

    @Test fun speedAndTiltOutrankDarkness() {
        assertEquals(Coaching.MOVE_SLOWER, eval(flow = 99.0, luma = 0.0))
        assertEquals(Coaching.DONT_TILT, eval(angular = 5.0, luma = 0.0))
    }

    @Test fun fewSurvivingTracksAskToKeepTheItemInTheBox() {
        assertEquals(Coaching.KEEP_ITEM_IN_BOX, eval(margin = config.warnTrackMargin - 0.01))
        assertEquals(Coaching.GOOD, eval(margin = config.warnTrackMargin))
        assertEquals(Coaching.TOO_BLURRY, eval(blur = 1.0, margin = 1.0)) // a sharper cause is named first
    }

    @Test fun swingingTheCumulativeRotationPastTheLimitIsToldToSlideInstead() {
        assertEquals(Coaching.GOOD, eval(rotation = config.swingHintDeg))
        assertEquals(Coaching.DONT_SWING_AROUND, eval(rotation = config.swingHintDeg + 0.1))
        assertEquals(Coaching.GOOD, eval(rotation = null)) // before tracking starts there is no rotation to judge
        // Slow cumulative swing (e.g. 22 deg over 3 s = 0.13 rad/s) never trips the speed-based tilt hint.
        assertEquals(Coaching.GOOD, eval(angular = 0.13, rotation = 22.0))
        // Sharper causes and the track warning outrank it; it outranks the pace hints.
        assertEquals(Coaching.DONT_TILT, eval(angular = 5.0, rotation = 90.0))
        assertEquals(Coaching.KEEP_ITEM_IN_BOX, eval(margin = 1.0, rotation = 90.0))
        assertEquals(Coaching.DONT_SWING_AROUND, eval(rotation = 90.0, pace = SlidePace(SweepStage.SWEEPING, 2_000, 0.0)))
    }

    @Test fun idleHoldIsToldToStartSliding() {
        fun hold(ms: Long) = SlidePace(SweepStage.WAITING_FOR_MOTION, ms, 0.0)
        assertEquals(Coaching.GOOD, eval(pace = hold(config.startHintMs - 1)))
        assertEquals(Coaching.START_SLIDING, eval(pace = hold(config.startHintMs)))
    }

    @Test fun aSlideTooSlowForTheTargetBeforeTheCapIsToldToGoFarther() {
        fun slide(ms: Long, progress: Double) = SlidePace(SweepStage.SWEEPING, ms, progress)
        assertEquals(Coaching.GOOD, eval(pace = slide(config.paceCheckAfterMs - 1, 0.0)))
        // 2 s in: the target is reached by the cap only at 25% or more of it (2 s of 8 s).
        assertEquals(Coaching.SLIDE_FURTHER, eval(pace = slide(2_000, 0.24)))
        assertEquals(Coaching.GOOD, eval(pace = slide(2_000, 0.25)))
        assertEquals(Coaching.GOOD, eval(pace = slide(6_000, 1.0)))
    }

    @Test fun onlyTiltAndSpeedCountAsViolations() {
        assertTrue(CoachingGate.countsAsViolation(Coaching.DONT_TILT))
        assertTrue(CoachingGate.countsAsViolation(Coaching.MOVE_SLOWER))
        for (hint in Coaching.entries - listOf(Coaching.DONT_TILT, Coaching.MOVE_SLOWER)) assertFalse("$hint", CoachingGate.countsAsViolation(hint))
    }

    @Test(expected = IllegalArgumentException::class)
    fun minimumSweepOutsideSpecWindowRejected() { CaptureConfig(sweepDurationMs = 5_000) }

    @Test(expected = IllegalArgumentException::class)
    fun minimumSweepShorterThanSpecWindowRejected() { CaptureConfig(sweepDurationMs = 1_400) }

    @Test
    fun manualFinishWaitsForTheMinimumAndTheCapAppliesAutomatically() {
        val c = CaptureConfig()
        assertFalse(c.canFinishSlide(2_999))
        assertFalse(c.shouldFinishSlide(2_999, finishRequested = true))
        assertFalse(c.shouldFinishSlide(2_999, finishRequested = false, targetReached = true))
        assertTrue(c.canFinishSlide(3_000))
        assertTrue(c.shouldFinishSlide(3_000, finishRequested = true))
        assertTrue(c.shouldFinishSlide(3_000, finishRequested = false, targetReached = true))
        assertFalse(c.shouldFinishSlide(7_999, finishRequested = false))
        assertTrue(c.shouldFinishSlide(8_000, finishRequested = false))
    }

    @Test fun manualFinishNeedsTheMinimumShareOfTheSlideTarget() {
        val c = CaptureConfig()
        assertFalse(c.canFinishSlide(3_000, c.minFinishProgress - 0.01))
        assertTrue(c.canFinishSlide(3_000, c.minFinishProgress))
        assertFalse(c.canFinishSlide(2_999, 1.0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun finishShareOutsideTheTargetRangeRejected() { CaptureConfig(minFinishProgress = 0.0) }

    @Test fun sweepWindowAcceptsOneAndAHalfToFourSeconds() {
        CaptureConfig(sweepDurationMs = 1_500)
        CaptureConfig(sweepDurationMs = 4_000)
    }

    @Test fun recorderClipCanHoldAFullSweep() {
        val c = CaptureConfig()
        assertTrue(c.recorderMinDurationMs <= c.recorderMaxDurationMs)
        assertTrue(c.recorderMinDurationMs >= c.sweepDurationMs)
    }
}
