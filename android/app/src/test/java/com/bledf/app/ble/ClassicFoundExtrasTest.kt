package com.bledf.app.ble

import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClassicFoundExtrasTest {
    @Test
    fun parse_knownRssiAndName() {
        val snap = ClassicFoundExtras.parse(
            address = "AA:BB:CC:DD:EE:FF",
            rssiShort = (-65).toShort(),
            nameFromDevice = "TOZO HT3",
            nameExtra = null,
            majorClass = BluetoothClass.Device.Major.AUDIO_VIDEO,
            deviceClass = 1024,
            deviceType = BluetoothDevice.DEVICE_TYPE_DUAL,
            bondState = BluetoothDevice.BOND_NONE,
        )
        assertEquals("TOZO HT3", snap.name)
        assertEquals(-65, snap.rssi)
        assertEquals(BluetoothClass.Device.Major.AUDIO_VIDEO, snap.majorClass)
    }

    @Test
    fun parse_unknownRssi() {
        val snap = ClassicFoundExtras.parse(
            address = "11:22:33:44:55:66",
            rssiShort = ClassicFoundExtras.RSSI_UNKNOWN,
            nameFromDevice = null,
            nameExtra = null,
            majorClass = null,
            deviceClass = null,
            deviceType = BluetoothDevice.DEVICE_TYPE_UNKNOWN,
            bondState = BluetoothDevice.BOND_NONE,
        )
        assertNull(snap.rssi)
        assertNull(snap.name)
    }

    @Test
    fun parse_nameExtraFallback() {
        val snap = ClassicFoundExtras.parse(
            address = "AA:BB:CC:DD:EE:00",
            rssiShort = (-70).toShort(),
            nameFromDevice = null,
            nameExtra = "Extra Name",
            majorClass = null,
            deviceClass = null,
            deviceType = BluetoothDevice.DEVICE_TYPE_CLASSIC,
            bondState = BluetoothDevice.BOND_BONDED,
        )
        assertEquals("Extra Name", snap.name)
    }

    @Test
    fun majorClassLabel_audio() {
        val label = BluetoothClassLabels.majorLabel(BluetoothClass.Device.Major.AUDIO_VIDEO)
        assertEquals("Audio/Video", label)
    }
}