package com.bledf.app.ble

import java.util.UUID

object BluetoothSigWriteProbe {
    fun isAllowedService(uuid: UUID): Boolean {
        val s = uuid.toString().lowercase()
        if (s.length != 36) return false
        val shortPart = s.substring(4, 8)
        if (!s.startsWith("0000") || !s.endsWith("-0000-1000-8000-00805f9b34fb")) return false
        return shortPart.startsWith("18")
    }
}