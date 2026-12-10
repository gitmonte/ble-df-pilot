package com.bledf.app.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.bledf.app.crash.bcStep
import com.bledf.app.log.SessionLogger
import org.json.JSONObject

class MicRouteMonitor(
    private val context: Context,
    private val logger: SessionLogger,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var registered = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            addedDevices.forEach { logDevice("mic_route_add", it) }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            removedDevices.forEach { logDevice("mic_route_remove", it) }
        }
    }

    fun start() {
        if (registered || audioManager == null) return
        if (Build.VERSION.SDK_INT < 23) return
        audioManager.registerAudioDeviceCallback(callback, null)
        registered = true
        bcStep("mic_route_monitor_start")
    }

    fun stop() {
        if (!registered || audioManager == null) return
        runCatching { audioManager.unregisterAudioDeviceCallback(callback) }
        registered = false
        bcStep("mic_route_monitor_stop")
    }

    private fun logDevice(text: String, device: AudioDeviceInfo) {
        val typeName = when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "builtin_mic"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bt_sco"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "ble_headset"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "usb_headset"
            else -> "type_${device.type}"
        }
        bcStep(text, typeName)
        logger.write(
            "event",
            JSONObject()
                .put("text", text)
                .put("device_type", device.type)
                .put("device_type_name", typeName)
                .put("product_name", device.productName?.toString() ?: JSONObject.NULL),
        )
    }
}