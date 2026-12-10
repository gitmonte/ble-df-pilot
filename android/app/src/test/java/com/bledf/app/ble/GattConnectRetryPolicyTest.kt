package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GattConnectRetryPolicyTest {

    @Test
    fun threeRetriesWithBackoffThenGiveUp() {
        val p = GattConnectRetryPolicy()
        val r1 = p.onConnectFailed()
        assertTrue(r1 is GattConnectRetryPolicy.FailedOutcome.ScheduleRetry)
        assertEquals(2_000L, (r1 as GattConnectRetryPolicy.FailedOutcome.ScheduleRetry).delayMs)
        val r2 = p.onConnectFailed()
        assertEquals(5_000L, (r2 as GattConnectRetryPolicy.FailedOutcome.ScheduleRetry).delayMs)
        val r3 = p.onConnectFailed()
        assertEquals(10_000L, (r3 as GattConnectRetryPolicy.FailedOutcome.ScheduleRetry).delayMs)
        val r4 = p.onConnectFailed()
        assertTrue(r4 is GattConnectRetryPolicy.FailedOutcome.GiveUp)
    }

    @Test
    fun resetOnModeSwitchAndSuccess() {
        val p = GattConnectRetryPolicy()
        p.onConnectFailed()
        p.resetForGattModeEntry()
        assertTrue(p.onConnectFailed() is GattConnectRetryPolicy.FailedOutcome.ScheduleRetry)
        p.onConnected()
        assertEquals(2_000L, (p.onConnectFailed() as GattConnectRetryPolicy.FailedOutcome.ScheduleRetry).delayMs)
    }

    @Test
    fun earbudSkipPolicyIsNotTransient() {
        val p = GattConnectRetryPolicy()
        assertTrue(!p.isTransient(GattFailureReason.LE_NOT_SUPPORTED))
    }
}