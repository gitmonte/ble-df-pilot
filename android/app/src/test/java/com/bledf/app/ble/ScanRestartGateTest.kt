package com.bledf.app.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanRestartGateTest {

    @Test
    fun blocksRapidRestartUnlessUrgent() {
        assertFalse(ScanRestartGate.shouldRestart(1000L, 500L, 1000L, urgent = false))
        assertTrue(ScanRestartGate.shouldRestart(1600L, 500L, 1000L, urgent = false))
        assertTrue(ScanRestartGate.shouldRestart(600L, 500L, 1000L, urgent = true))
    }
}