package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicDiscoverySchedulerTest {
    @Test
    fun delayAfterFinished_defaultGap() {
        assertEquals(2000L, ClassicDiscoveryScheduler.delayAfterFinishedMs())
    }

    @Test
    fun shouldRunDiscovery_requiresScanAndEnabled() {
        assertTrue(ClassicDiscoveryScheduler.shouldRunDiscovery(scanActive = true, classicEnabled = true))
        assertFalse(ClassicDiscoveryScheduler.shouldRunDiscovery(scanActive = false, classicEnabled = true))
        assertFalse(ClassicDiscoveryScheduler.shouldRunDiscovery(scanActive = true, classicEnabled = false))
    }

    @Test
    fun nextCycle_incrementsOnFinish() {
        assertEquals(2, ClassicDiscoveryScheduler.nextCycleNumber(1, discoveryFinished = true))
        assertEquals(1, ClassicDiscoveryScheduler.nextCycleNumber(1, discoveryFinished = false))
    }
}