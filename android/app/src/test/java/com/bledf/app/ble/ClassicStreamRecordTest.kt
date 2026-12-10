package com.bledf.app.ble

import android.bluetooth.BluetoothDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicStreamRecordTest {
    @Test
    fun serializeFound_containsFields() {
        val snap = ClassicFoundSnapshot(
            address = "AA:BB:CC:DD:EE:FF",
            name = "TOZO HT3",
            rssi = -62,
            majorClass = 4,
            deviceClass = 1024,
            deviceType = BluetoothDevice.DEVICE_TYPE_DUAL,
            bondState = BluetoothDevice.BOND_NONE,
        )
        val serialized = ClassicStreamRecord.serializeFound(
            wallMs = 1_700_000_000_000L,
            elapsedNs = 99L,
            snapshot = snap,
            discoveryCycle = 3,
            sessionId = "sess-1",
        )
        assertTrue(serialized.contains("\"record_type\":\"bt_classic\""))
        assertTrue(serialized.contains("\"event\":\"found\""))
        assertTrue(serialized.contains("\"TOZO HT3\""))
        assertTrue(serialized.contains("\"discovery_cycle\":3"))
        assertTrue(serialized.contains("\"session_id\":\"sess-1\""))
    }

    @Test
    fun serializeCycleSummary_containsLeSplit() {
        val line = ClassicStreamRecord.serializeCycleSummary(
            wallMs = 100L,
            elapsedNs = 1L,
            discoveryCycle = 2,
            durationMs = 12_000L,
            leDuring = 42.0,
            leNotDuring = 55.0,
            leDuringCount = 100,
            leNotDuringCount = 200,
            sessionId = "s",
        )
        assertTrue(line.contains("\"le_ads_per_sec_during\":42.0"))
        assertTrue(line.contains("\"le_ads_per_sec_not_during\":55.0"))
        assertEquals(true, line.contains("\"event\":\"cycle_summary\""))
    }
}