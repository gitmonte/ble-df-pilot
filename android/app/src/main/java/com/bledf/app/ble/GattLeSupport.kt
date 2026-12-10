package com.bledf.app.ble

import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice

object GattLeSupport {
    fun isClassicAudioBonded(deviceType: Int, majorDeviceClass: Int?): Boolean {
        if (deviceType == BluetoothDevice.DEVICE_TYPE_CLASSIC) return true
        if (majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO) return true
        return false
    }

    fun shouldSkipGattRetries(
        bondedClassicAudio: Boolean,
        lastAdvertConnectable: Boolean?,
    ): GattFailureReason? {
        if (bondedClassicAudio) return GattFailureReason.LE_NOT_SUPPORTED
        if (lastAdvertConnectable == false) return GattFailureReason.NOT_CONNECTABLE
        return null
    }
}