package com.bledf.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.bledf.app.crash.bcStep
import com.bledf.app.log.SessionLogger
import com.bledf.app.util.ResultPipeline
import no.nordicsemi.android.ble.observer.ConnectionObserver
import org.json.JSONObject
import java.util.Locale

@SuppressLint("MissingPermission")
class GattRssiManager(
    private val context: Context,
    private val logger: SessionLogger,
    private val training: TrainingDatasetCoordinator,
    private val scanLookup: ScanLookup,
    private val probeWrites: () -> Boolean,
    private val recordingActive: () -> Boolean,
    private val onPageRecord: (JSONObject) -> Unit,
    private val publishUi: (Runnable) -> Unit,
) {
    interface ScanLookup {
        fun targetTokens(): Set<String>
        fun pickedAddress(): String?
        fun lastTargetAdvert(): LastTargetAdvert?
    }

    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val gattThread = HandlerThread("bledf-gatt").apply { start() }
    private val gattHandler = Handler(gattThread.looper)
    private var nordic: NordicGattBleManager? = null
    private var connectedAddress: String? = null
    private val connectRetry = GattConnectRetryPolicy()
    private val retryConnectRunnable = Runnable { connectIfNeeded("retry") }
    private var uiPipeline: ResultPipeline<JSONObject, JSONObject>? = null
  @Volatile
    private var skipRetriesReason: GattFailureReason? = null

    private val nordicHost = object : NordicGattBleManager.Host {
        override fun onDeviceReady(manager: NordicGattBleManager) {
            training.setGattConnected(true)
            connectRetry.onConnected()
            manager.scheduleRssiPolling()
            bcStep("gatt_connected", connectedAddress ?: "")
            training.logTrainingEvent(
                "gatt_connected",
                JSONObject().put("address", connectedAddress).put("status", 0),
            )
        }

        override fun onRssi(rssi: Int) {
            val addr = connectedAddress ?: return
            if (!recordingActive()) return
            val mono = SystemClock.elapsedRealtimeNanos()
            val wall = System.currentTimeMillis()
            val line = training.logGattRssi(addr, mono, wall, rssi, 0)
            uiPipeline?.submit(training.envelopeForPage(line))
        }

        override fun onDisconnected(status: Int) {
            training.setGattConnected(false)
            nordic?.stopRssiPolling()
            bcStep("gatt_disconnected", status.toString())
            training.logTrainingEvent(
                "gatt_disconnected",
                JSONObject().put("status", status).put("address", connectedAddress),
            )
            if (training.currentRssiMode() == "gatt" && recordingActive()) {
                maybeRetryConnect(status, GattFailureReason.LINK_LOST)
            }
        }

        override fun onConnectFailed(status: Int, reason: GattFailureReason?) {
            failConnect(status, reason)
        }

        override fun logTraining(event: String, body: JSONObject) {
            if (recordingActive()) training.logTrainingEvent(event, body)
        }

        override fun probeWrites(): Boolean = probeWrites()
    }

    fun start() {
        nordic = NordicGattBleManager(context, gattHandler, nordicHost).also { mgr ->
            mgr.setConnectionObserver(object : ConnectionObserver {
                override fun onDeviceConnecting(device: BluetoothDevice) {}
                override fun onDeviceConnected(device: BluetoothDevice) {}
                override fun onDeviceFailedToConnect(device: BluetoothDevice, reason: Int) {
                    gattHandler.post {
                        val mapped = when (reason) {
                            ConnectionObserver.REASON_TIMEOUT -> GattFailureReason.CONNECT_TIMEOUT
                            else -> GattFailureReason.fromStatus(reason, BluetoothProfile.STATE_DISCONNECTED)
                        }
                        failConnect(reason, mapped)
                    }
                }

                override fun onDeviceReady(device: BluetoothDevice) {}
                override fun onDeviceDisconnecting(device: BluetoothDevice) {}
                override fun onDeviceDisconnected(device: BluetoothDevice, reason: Int) {
                    gattHandler.post { nordicHost.onDisconnected(reason) }
                }
            })
        }
        uiPipeline = ResultPipeline(
            "bledf-gatt-ui",
            { rec -> rec },
            { task -> publishUi(task) },
            { rec -> onPageRecord(rec) },
        )
    }

    fun setRecordingActive(active: Boolean) {
        gattHandler.post {
            if (active && training.currentRssiMode() == "gatt") {
                connectIfNeeded("recording_on")
            } else {
                gattHandler.removeCallbacks(retryConnectRunnable)
                disconnectInternal("recording_off")
            }
        }
    }

    fun setModeGatt() {
        gattHandler.post {
            gattHandler.removeCallbacks(retryConnectRunnable)
            connectRetry.resetForGattModeEntry()
            if (recordingActive()) connectIfNeeded("mode_gatt")
        }
    }

    fun setModePassive() {
        gattHandler.post {
            gattHandler.removeCallbacks(retryConnectRunnable)
            disconnectInternal("mode_passive")
        }
    }

    fun onTargetChanged() {
        gattHandler.post {
            connectRetry.resetForTargetChange()
            skipRetriesReason = null
            disconnectInternal("target_change")
            if (training.currentRssiMode() == "gatt" && recordingActive()) {
                connectIfNeeded("target_change")
            }
        }
    }

    fun release() {
        gattHandler.post {
            gattHandler.removeCallbacks(retryConnectRunnable)
            disconnectInternal("release")
            uiPipeline?.close()
            uiPipeline = null
            nordic?.close()
            nordic = null
        }
        gattThread.quitSafely()
    }

    private fun hasConnectPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun bondedDevices(): List<BondedDevice> {
        if (!hasConnectPermission()) return emptyList()
        return try {
            adapter?.bondedDevices.orEmpty().map { dev ->
                BondedDevice(dev.address, dev.name)
            }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    private fun classifyBonded(address: String): Boolean {
        if (!hasConnectPermission()) return false
        val device = adapter?.getRemoteDevice(address) ?: return false
        val type = device.type
        val major = runCatching { device.bluetoothClass?.majorDeviceClass }.getOrNull()
        return GattLeSupport.isClassicAudioBonded(type, major)
    }

    private fun connectIfNeeded(reason: String) {
        if (!recordingActive()) return
        if (training.currentRssiMode() != "gatt") return
        skipRetriesReason?.let { publishFailure(it, -1); return }
        if (!hasConnectPermission()) {
            publishFailure(GattFailureReason.NO_CONNECT_PERMISSION, -1)
            return
        }
        val lookup = GattTargetResolver.resolve(
            pickedAddress = scanLookup.pickedAddress(),
            targetNameTokens = scanLookup.targetTokens(),
            bonded = bondedDevices(),
            lastAdvert = scanLookup.lastTargetAdvert(),
        )
        if (lookup.address == null) {
            publishFailure(lookup.reason ?: GattFailureReason.TARGET_NOT_FOUND, -1)
            return
        }
        val addr = lookup.address
        bcStep("gatt_target_source", "${lookup.source}:${addr.takeLast(8)}")
        val lastAd = scanLookup.lastTargetAdvert()
        val bondedClassic = classifyBonded(addr)
        GattLeSupport.shouldSkipGattRetries(bondedClassic, lastAd?.connectable)?.let { skip ->
            skipRetriesReason = skip
            publishFailure(skip, -1)
            return
        }
        if (connectedAddress == addr && nordic?.isConnected == true) return
        disconnectInternal("reconnect")
        val device = adapter?.getRemoteDevice(addr) ?: run {
            publishFailure(GattFailureReason.TARGET_NOT_FOUND, -1)
            return
        }
        connectedAddress = addr
        bcStep("gatt_connect_start", addr)
        if (recordingActive()) {
            training.logTrainingEvent("gatt_connect_start", JSONObject().put("address", addr).put("reason", reason))
        }
        val mgr = nordic ?: return
        mgr.connect(device)
            .useAutoConnect(false)
            .timeout(15_000L)
            .fail { _, status ->
                gattHandler.post {
                    val mapped = GattFailureReason.fromStatus(status, BluetoothProfile.STATE_DISCONNECTED)
                        ?: GattFailureReason.DEVICE_REFUSED
                    failConnect(status, mapped)
                }
            }
            .enqueue()
    }

    private fun failConnect(status: Int, reason: GattFailureReason?) {
        training.setGattConnected(false)
        nordic?.stopRssiPolling()
        bcStep("gatt_connect_failed", "${reason?.name ?: "?"}:$status")
        val payload = JSONObject()
            .put("status", status)
            .put("reason", reason?.name ?: JSONObject.NULL)
            .put("reason_text", reason?.pageMessage ?: "")
            .put("text", "gatt_connect_failed")
        if (recordingActive()) training.logTrainingEvent("gatt_connect_failed", payload)
        publishEvent(payload)
        maybeRetryConnect(status, reason)
    }

    private fun maybeRetryConnect(status: Int, reason: GattFailureReason?) {
        if (training.currentRssiMode() != "gatt" || !recordingActive()) return
        if (skipRetriesReason != null) return
        if (!connectRetry.isTransient(reason) && reason != GattFailureReason.LINK_LOST) return
        when (val outcome = connectRetry.onConnectFailed()) {
            is GattConnectRetryPolicy.FailedOutcome.ScheduleRetry -> {
                gattHandler.removeCallbacks(retryConnectRunnable)
                gattHandler.postDelayed(retryConnectRunnable, outcome.delayMs)
            }
            is GattConnectRetryPolicy.FailedOutcome.GiveUp -> {
                publishFailure(GattFailureReason.GAVE_UP, status)
            }
        }
    }

    private fun publishFailure(reason: GattFailureReason, status: Int) {
        bcStep("gatt_connect_gave_up", "${reason.name}/$status")
        val payload = JSONObject()
            .put("status", status)
            .put("reason", reason.name)
            .put("reason_text", reason.pageMessage)
            .put("text", if (reason == GattFailureReason.GAVE_UP) "gatt_connect_gave_up" else "gatt_connect_failed")
        if (recordingActive()) training.logTrainingEvent(payload.getString("text"), payload)
        publishEvent(payload)
    }

    private fun disconnectInternal(reason: String) {
        gattHandler.removeCallbacks(retryConnectRunnable)
        nordic?.stopRssiPolling()
        runCatching {
            nordic?.disconnect()?.enqueue()
        }
        connectedAddress = null
        training.setGattConnected(false)
        if (recordingActive()) {
            training.logTrainingEvent("gatt_close", JSONObject().put("reason", reason))
        }
    }

    private fun publishEvent(payload: JSONObject) {
        val rec = JSONObject().put("payload", payload).put("ts_wall_ms", System.currentTimeMillis())
        uiPipeline?.submit(rec)
    }
}