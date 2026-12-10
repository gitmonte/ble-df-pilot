package com.bledf.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import android.os.Handler
import no.nordicsemi.android.ble.BleManager
import no.nordicsemi.android.ble.ConnectionPriorityRequest
import no.nordicsemi.android.ble.callback.DataReceivedCallback
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@SuppressLint("MissingPermission")
class NordicGattBleManager(
    context: Context,
    private val gattHandler: Handler,
    private val host: Host,
) : BleManager(context, gattHandler) {

    interface Host {
        fun onDeviceReady(manager: NordicGattBleManager)
        fun onRssi(rssi: Int)
        fun onDisconnected(status: Int)
        fun onConnectFailed(status: Int, reason: GattFailureReason?)
        fun logTraining(event: String, body: JSONObject)
        fun probeWrites(): Boolean
    }

    private val pollIntervalMs = 400L
    private val pollRunnable = Runnable { issueRssiRead() }
    private var gattRef: BluetoothGatt? = null

    override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean {
        gattRef = gatt
        return true
    }

    override fun isOptionalServiceSupported(gatt: BluetoothGatt): Boolean = false

    override fun initialize() {
        requestMtu(247).enqueue()
        requestConnectionPriority(ConnectionPriorityRequest.CONNECTION_PRIORITY_HIGH).enqueue()
        readPhy().enqueue()
    }

    override fun onDeviceReady() {
        logServiceMap()
        readTxPowerIfPresent()
        queueSigProbeReads()
        host.onDeviceReady(this)
    }

    fun scheduleRssiPolling() {
        gattHandler.removeCallbacks(pollRunnable)
        gattHandler.post(pollRunnable)
    }

    fun stopRssiPolling() {
        gattHandler.removeCallbacks(pollRunnable)
    }

    private fun issueRssiRead() {
        if (!isConnected) return
        readRssi()
            .with { _, rssi -> host.onRssi(rssi) }
            .fail { _, status ->
                host.onConnectFailed(status, GattFailureReason.fromStatus(status, 0))
            }
            .done { gattHandler.postDelayed(pollRunnable, pollIntervalMs) }
            .enqueue()
    }

    private fun readTxPowerIfPresent() {
        val svc = gattRef?.getService(UUID.fromString("00001804-0000-1000-8000-00805f9b34fb"))
        val ch = svc?.getCharacteristic(UUID.fromString("00002a07-0000-1000-8000-00805f9b34fb"))
        if (ch == null) {
            host.logTraining("gatt_txpower_read", JSONObject().put("result", "absent"))
            return
        }
        readCharacteristic(ch)
            .with(DataReceivedCallback { _, data ->
                val bytes = data?.value
                val level = if (bytes != null && bytes.isNotEmpty()) bytes[0].toInt() else null
                host.logTraining(
                    "gatt_txpower_read",
                    JSONObject().put("result", "ok").put("level", level ?: JSONObject.NULL),
                )
            })
            .fail { _, status ->
                host.logTraining(
                    "gatt_txpower_read",
                    JSONObject().put("result", "error").put("status", status),
                )
            }
            .enqueue()
    }

    private fun queueSigProbeReads() {
        if (!host.probeWrites()) return
        val g = gattRef ?: return
        g.services.forEach { svc ->
            if (!BluetoothSigWriteProbe.isAllowedService(svc.uuid)) return@forEach
            svc.characteristics.forEach { ch ->
                val props = ch.properties
                val writable = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                    (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                if (!writable) return@forEach
                val readable = (props and BluetoothGattCharacteristic.PROPERTY_READ) != 0
                if (!readable) {
                    host.logTraining(
                        "gatt_write_probe",
                        JSONObject()
                            .put("uuid", ch.uuid.toString())
                            .put("result", "skipped")
                            .put("reason", "not_readable"),
                    )
                    return@forEach
                }
                readCharacteristic(ch).enqueue()
            }
        }
    }

    private fun logServiceMap() {
        val g = gattRef ?: return
        val arr = JSONArray()
        g.services.forEach { svc ->
            val svcObj = JSONObject()
                .put("uuid", svc.uuid.toString())
                .put("type", svc.type)
            val chars = JSONArray()
            svc.characteristics.forEach { ch ->
                chars.put(
                    JSONObject()
                        .put("uuid", ch.uuid.toString())
                        .put("properties", ch.properties),
                )
            }
            svcObj.put("characteristics", chars)
            arr.put(svcObj)
        }
        host.logTraining(
            "gatt_service_map",
            JSONObject().put("services", arr).put("count", arr.length()),
        )
    }
}