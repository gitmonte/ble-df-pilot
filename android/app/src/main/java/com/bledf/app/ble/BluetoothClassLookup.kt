package com.bledf.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

object BluetoothClassLookup {
    @SuppressLint("MissingPermission")
    fun enrich(context: Context, base: TargetDeviceInfo): TargetDeviceInfo {
        val addr = base.address ?: return base
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return base
        }
        return try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            val device = adapter?.getRemoteDevice(addr) ?: return base
            val btClass = device.bluetoothClass ?: return base
            base.copy(
                deviceClassMajor = btClass.majorDeviceClass,
                deviceClassMinor = btClass.deviceClass and 0xFC,
                deviceClass = btClass.deviceClass,
            )
        } catch (_: Exception) {
            base
        }
    }
}