package org.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanStartLimiterTest {
    private var now = 0L
    private fun limiter() = ScanStartLimiter(maxStarts = 4, windowMs = 30_000L, nowMs = { now })

    @Test
    fun allowsFourStartsInThirtySecondsThenBlocks() {
        val lim = limiter()
        repeat(4) {
            assertTrue(lim.canStart())
            lim.recordStart()
            now += 1_000L
        }
        assertEquals(4, lim.startsInWindow())
        assertFalse(lim.canStart())
        assertTrue(lim.waitMs() > 0L)
    }

    @Test
    fun slotFreesAfterWindowElapses() {
        val lim = limiter()
        repeat(4) {
            lim.recordStart()
            now += 2_000L
        }
        assertFalse(lim.canStart())
        now = 30_000L
        assertTrue(lim.canStart())
        assertEquals(0L, lim.waitMs())
    }

    @Test
    fun tooFrequentAppliesIncreasingBackoff() {
        val lim = limiter()
        lim.onTooFrequent()
        assertFalse(lim.canStart())
        assertEquals(15_000L, lim.waitMs())
        now = 15_000L
        assertTrue(lim.canStart())
        lim.onTooFrequent()
        assertEquals(30_000L, lim.waitMs())
        now = 45_000L
        assertTrue(lim.canStart())
        lim.onScanHealthy()
        lim.onTooFrequent()
        assertEquals(15_000L, lim.waitMs())
    }
}
