package com.bledf.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlushPolicyTest {
    @Test
    fun drainMaxPerKind() {
        assertEquals(20, FlushPolicy.drainMax("ble"))
        assertEquals(40, FlushPolicy.drainMax("sensors"))
        assertEquals(20, FlushPolicy.drainMax("event"))
        assertEquals(20, FlushPolicy.drainMax("other"))
    }

    @Test
    fun excessBleToDropBelowCapIsZero() {
        assertEquals(0, FlushPolicy.excessBleToDrop(0))
        assertEquals(0, FlushPolicy.excessBleToDrop(200))
    }

    @Test
    fun excessBleToDropKeepsNewestCap() {
        assertEquals(50, FlushPolicy.excessBleToDrop(250))
        assertEquals(1, FlushPolicy.excessBleToDrop(201))
    }

    @Test
    fun scheduleFlushOnlyWhenNonePending() {
        assertTrue(FlushPolicy.shouldScheduleFlush(hasPendingFlush = false))
        assertFalse(FlushPolicy.shouldScheduleFlush(hasPendingFlush = true))
    }

    @Test
    fun flushIntervalIsQuarterSecond() {
        assertEquals(250L, FlushPolicy.FLUSH_INTERVAL_MS)
    }

    @Test
    fun pageBleFlushIntervalIs100ms() {
        assertEquals(100L, FlushPolicy.PAGE_BLE_FLUSH_MS)
    }
}