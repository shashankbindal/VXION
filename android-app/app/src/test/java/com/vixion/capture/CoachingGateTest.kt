package com.vixion.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachingGateTest {
    private val config = CaptureConfig()
    private fun eval(angular: Double = 0.0, flow: Double? = 0.5, blur: Double = 500.0) =
        CoachingGate.evaluate(GateInput(angular, flow, blur), config)

    @Test fun steadySharpSlideIsGood() = assertEquals(Coaching.GOOD, eval())
    @Test fun tiltingTriggersDontTilt() = assertEquals(Coaching.DONT_TILT, eval(angular = config.maxAngularSpeedRadPerS + 0.1))
    @Test fun fastSlideTriggersMoveSlower() = assertEquals(Coaching.MOVE_SLOWER, eval(flow = config.maxFlowRoiWidthsPerS + 1))
    @Test fun lowLaplacianVarianceIsBlurry() = assertEquals(Coaching.TOO_BLURRY, eval(blur = 1.0))
    @Test fun tiltOutranksSpeedAndBlur() = assertEquals(Coaching.DONT_TILT, eval(angular = 5.0, flow = 99.0, blur = 0.0))
    @Test fun missingFlowIsNotTooFast() = assertEquals(Coaching.GOOD, eval(flow = null))

    @Test fun onlyTiltAndSpeedCountAsViolations() {
        assertTrue(CoachingGate.countsAsViolation(Coaching.DONT_TILT))
        assertTrue(CoachingGate.countsAsViolation(Coaching.MOVE_SLOWER))
        assertFalse(CoachingGate.countsAsViolation(Coaching.TOO_BLURRY))
        assertFalse(CoachingGate.countsAsViolation(Coaching.GOOD))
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
