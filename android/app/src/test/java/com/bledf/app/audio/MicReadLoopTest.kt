package com.bledf.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MicReadLoopTest {

    @Test
    fun positiveContinues() {
        assertEquals(MicReadLoop.Step.Continue, MicReadLoop.afterRead(512, 0))
    }

    @Test
    fun zeroSleepsWithBackoff() {
        val s0 = MicReadLoop.afterRead(0, 0) as MicReadLoop.Step.SleepMs
        val s9 = MicReadLoop.afterRead(0, 9) as MicReadLoop.Step.SleepMs
        assertTrue(s0.ms >= 2)
        assertTrue(s9.ms <= 20)
    }

    @Test
    fun negativeStops() {
        val stop = MicReadLoop.afterRead(-3, 0) as MicReadLoop.Step.Stop
        assertEquals(-3, stop.errorCode)
    }
}