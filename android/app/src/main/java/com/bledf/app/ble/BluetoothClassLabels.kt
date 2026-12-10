package com.bledf.app.ble

import android.bluetooth.BluetoothClass

object BluetoothClassLabels {
    fun majorLabel(major: Int?): String? {
        if (major == null) return null
        return when (major) {
            BluetoothClass.Device.Major.MISC -> "Misc"
            BluetoothClass.Device.Major.COMPUTER -> "Computer"
            BluetoothClass.Device.Major.PHONE -> "Phone"
            BluetoothClass.Device.Major.NETWORKING -> "Networking"
            BluetoothClass.Device.Major.AUDIO_VIDEO -> "Audio/Video"
            BluetoothClass.Device.Major.PERIPHERAL -> "Peripheral"
            BluetoothClass.Device.Major.IMAGING -> "Imaging"
            BluetoothClass.Device.Major.WEARABLE -> "Wearable"
            BluetoothClass.Device.Major.TOY -> "Toy"
            BluetoothClass.Device.Major.HEALTH -> "Health"
            BluetoothClass.Device.Major.UNCATEGORIZED -> "Uncategorized"
            else -> "Major $major"
        }
    }
}