package com.bledf.app.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LifecycleStopTest {
    @Test
    fun stopServiceWhenUserFinishesActivity() {
        assertTrue(shouldStopServiceOnDestroy(isFinishing = true, isChangingConfigurations = false))
    }

    @Test
    fun doNotStopOnConfigurationChange() {
        assertFalse(shouldStopServiceOnDestroy(isFinishing = true, isChangingConfigurations = true))
    }

    @Test
    fun doNotStopWhenNotFinishing() {
        assertFalse(shouldStopServiceOnDestroy(isFinishing = false, isChangingConfigurations = false))
    }
}