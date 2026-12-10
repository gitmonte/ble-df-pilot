package com.bledf.app.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothProfile

enum class GattFailureReason(val pageMessage: String) {
    NO_CONNECT_PERMISSION("Bluetooth connect permission missing"),
    NO_TARGET_SELECTED("No target device selected"),
    TARGET_NOT_FOUND("Target device not found (not paired and no recent advert)"),
    NOT_CONNECTABLE("Target is not connectable over BLE"),
    CONNECT_TIMEOUT("GATT connect timed out"),
    GATT_ERROR_133("GATT error 133 (retrying)"),
    LINK_LOST("Bluetooth link lost"),
    DEVICE_REFUSED("Device refused the connection"),
    LE_NOT_SUPPORTED(
        "This device (e.g. earbuds connected for audio) does not offer a Bluetooth LE connection, " +
            "so GATT signal strength is not available. Use Passive scan.",
    ),
    GAVE_UP("Gave up connecting after retries"),
    ;

    companion object {
        fun fromStatus(status: Int, newState: Int): GattFailureReason? = when {
            status == 133 -> GATT_ERROR_133
            status == 8 || status == 19 || status == 22 -> LINK_LOST
            newState == BluetoothProfile.STATE_DISCONNECTED && status != BluetoothGatt.GATT_SUCCESS ->
                DEVICE_REFUSED
            else -> null
        }
    }
}