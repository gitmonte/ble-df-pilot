package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LeAdsSplitCounterTest {
    @Test
    fun noteAd_splitsBuckets() {
        val counter = LeAdsSplitCounter(windowMs = 100L)
        counter.noteAd(duringClassicDiscovery = true)
        counter.noteAd(duringClassicDiscovery = true)
        counter.noteAd(duringClassicDiscovery = false)
        val totals = counter.peekTotals()
        assertEquals(2, totals.duringDiscovery)
        assertEquals(1, totals.notDuringDiscovery)
    }

    @Test
    fun snapshot_rollsRatesAfterWindow() {
        val counter = LeAdsSplitCounter(windowMs = 50L)
        counter.noteAd(true)
        counter.noteAd(false)
        Thread.sleep(60L)
        val rates = counter.snapshot(System.currentTimeMillis())
        assertTrue(rates.duringDiscovery >= 0.0)
        assertTrue(rates.notDuringDiscovery >= 0.0)
    }

    @Test
    fun cycleTotalsAndReset_clears() {
        val counter = LeAdsSplitCounter()
        counter.noteAd(true)
        val totals = counter.cycleTotalsAndReset()
        assertEquals(1, totals.duringDiscovery)
        assertEquals(0, counter.peekTotals().duringDiscovery)
    }
}