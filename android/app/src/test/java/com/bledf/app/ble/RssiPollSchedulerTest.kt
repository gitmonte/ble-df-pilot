package com.bledf.app.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RssiPollSchedulerTest {

    @Test
    fun oneInFlightUntilCallback() {
        val s = RssiPollScheduler()
        s.resetActive()
        assertTrue(s.canIssuePoll())
        assertTrue(s.onPollIssued())
        assertFalse(s.canIssuePoll())
        assertFalse(s.onPollIssued())
        s.onPollFinished()
        assertTrue(s.canIssuePoll())
    }

    @Test
    fun timeoutClearsInFlight() {
        val s = RssiPollScheduler()
        s.onPollIssued()
        s.onPollFinished()
        assertTrue(s.canIssuePoll())
    }

    @Test
    fun stopOnDisconnectAndPassive() {
        val s = RssiPollScheduler()
        s.onPollIssued()
        s.stop()
        assertFalse(s.canIssuePoll())
        s.resetActive()
        assertTrue(s.canIssuePoll())
        s.stop()
        assertFalse(s.canIssuePoll())
    }
}