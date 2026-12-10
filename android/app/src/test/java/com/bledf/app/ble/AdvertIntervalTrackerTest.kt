package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdvertIntervalTrackerTest {

    @Test
    fun intervalBetweenAdverts() {
        val t = AdvertIntervalTracker()
        val addr = "aa:bb:cc:dd:ee:ff"
        assertNull(t.intervalMsFor(addr, 1_000_000_000L))
        assertEquals(500L, t.intervalMsFor(addr, 1_500_000_000L))
        assertEquals(200L, t.intervalMsFor(addr, 1_700_000_000L))
    }
}