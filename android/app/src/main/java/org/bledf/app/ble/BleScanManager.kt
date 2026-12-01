package org.bledf.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import org.bledf.app.AppStatus
import org.bledf.app.log.SessionLogger
import org.bledf.app.util.Hex
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class BleScanManager(
    private val context: Context,
    private val logger: SessionLogger,
    private val onAdForPage: (JSONObject) -> Unit,
    private val onScanEvent: (JSONObject) -> Unit = {}
) {
    data class LastAd(
        val rssi: Int,
        val address: String,
        val name: String?,
        val isTarget: Boolean,
        val tsMs: Long
    )

    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val targetTokens = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var running = false
    @Volatile
    private var receiverRegistered = false
    private val lastAdElapsed = AtomicLong(0L)
    private val lastAny = AtomicReference<LastAd?>(null)
    private val lastTarget = AtomicReference<LastAd?>(null)
    @Volatile
    private var lastFailCode: Int? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastRestartMs = 0L
    private var lastHealthyAdMs = 0L
    private val limiter = ScanStartLimiter(nowMs = { SystemClock.elapsedRealtime() })
    private val retry = Runnable { restart("scan_failed_retry") }
    private val pre30Refresh = Runnable { restart("pre_30min_refresh") }
    private val healthCheck: Runnable = object : Runnable {
        override fun run() {
            if (lastAdAgeMs() >= HEALTH_QUIET_MS) restartIfQuiet("health_quiet", HEALTH_QUIET_MS)
            handler.removeCallbacks(this)
            handler.postDelayed(this, HEALTH_PERIOD_MS)
        }
    }

    companion object {
        private const val PRE_30MIN_REFRESH_MS = 25L * 60L * 1000L
        private const val HEALTH_QUIET_MS = 8_000L
        private const val HEALTH_PERIOD_MS = 8_000L
        private const val MIN_RESTART_GAP_MS = 1_000L
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> restart("adapter_on")
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                    handler.removeCallbacks(retry)
                    stop()
                    AppStatus.setBleNote("Bluetooth is off")
                    logger.write("event", JSONObject().put("text", "ble_adapter_off"))
                    onScanEvent(JSONObject().put("text", "ble_adapter_off"))
                }
            }
        }
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handle(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handle(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            running = false
            lastFailCode = errorCode
            AppStatus.setBleNote("scan failed $errorCode")
            val payload = JSONObject()
                .put("text", "ble_scan_failed")
                .put("error_code", errorCode)
            logger.write("event", payload)
            onScanEvent(payload)
            if (errorCode == 6) limiter.onTooFrequent()
            val delay = when (errorCode) {
                6 -> maxOf(30_000L, limiter.waitMs())
                4 -> 0L
                else -> maxOf(5_000L, limiter.waitMs())
            }
            if (delay > 0L) {
                handler.removeCallbacks(retry)
                handler.postDelayed(retry, delay)
            }
        }
    }

    fun setTargetFilter(raw: String) {
        targetTokens.clear()
        raw.split('\n', ',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { token ->
                targetTokens.add(token.lowercase(Locale.US))
            }
        AppStatus.setTargetFilter(
            if (targetTokens.isEmpty()) "(all devices logged)" else targetTokens.joinToString(", ")
        )
    }

    fun isRunning(): Boolean = running

    fun lastAdAgeMs(): Long {
        val t = lastAdElapsed.get()
        if (t == 0L) return Long.MAX_VALUE
        return SystemClock.elapsedRealtime() - t
    }

    fun lastTargetOrAny(): LastAd? = lastTarget.get() ?: lastAny.get()

    fun lastFailCode(): Int? = lastFailCode

    fun hasScanPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun restart(reason: String) {
        val now = System.currentTimeMillis()
        val urgent = reason == "permissions" || reason == "adapter_on"
        if (!urgent && now - lastRestartMs < MIN_RESTART_GAP_MS) {
            return
        }
        lastRestartMs = now
        stop()
        start(reason)
    }

    fun requestRecover(reason: String = "page_recover") {
        handler.post { restartIfQuiet(reason, HEALTH_QUIET_MS) }
    }

    fun restartIfQuiet(reason: String, quietMs: Long = 5_000L) {
        val adapter = adapter
        if (adapter == null || !adapter.isEnabled) return
        if (!hasScanPermission()) return
        if (lastAdAgeMs() < quietMs) return
        restart(reason)
    }

    fun listenForAdapter() {
        if (receiverRegistered) return
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(btReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(btReceiver, filter)
        }
        receiverRegistered = true
    }

    @SuppressLint("MissingPermission")
    fun start(reason: String = "start") {
        listenForAdapter()
        val adapter = adapter
        if (adapter == null) {
            AppStatus.setBleNote("no Bluetooth adapter")
            return
        }
        if (!hasScanPermission()) {
            AppStatus.setBleNote("need Nearby devices permission")
            logger.write("event", JSONObject().put("text", "ble_scan_need_permission"))
            return
        }
        if (!adapter.isEnabled) {
            AppStatus.setBleNote("Bluetooth is off")
            logger.write("event", JSONObject().put("text", "ble_adapter_off"))
            onScanEvent(JSONObject().put("text", "ble_adapter_off"))
            return
        }
        if (running) return
        val wait = limiter.waitMs()
        if (wait > 0L) {
            AppStatus.setBleNote("scan waiting ${wait}ms (rate limit)")
            logger.write(
                "event",
                JSONObject()
                    .put("text", "ble_scan_deferred")
                    .put("wait_ms", wait)
                    .put("reason", reason)
            )
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, wait)
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            AppStatus.setBleNote("no LE scanner")
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, 2_000L)
            return
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0L)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setLegacy(true)
            .build()
        try {
            limiter.recordStart()
            scanner.startScan(null, settings, callback)
        } catch (e: Exception) {
            running = false
            AppStatus.setBleNote("scan start failed")
            logger.write(
                "event",
                JSONObject()
                    .put("text", "ble_scan_start_failed")
                    .put("reason", e.message ?: "exception")
            )
            onScanEvent(
                JSONObject()
                    .put("text", "ble_scan_start_failed")
                    .put("reason", e.message ?: "exception")
            )
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, maxOf(5_000L, limiter.waitMs()))
            return
        }
        running = true
        lastFailCode = null
        AppStatus.setBleNote("LE scan running")
        logger.write(
            "event",
            JSONObject()
                .put("text", "ble_scan_start")
                .put("mode", "low_latency")
                .put("report_delay_ms", 0)
                .put("reason", reason)
        )
        onScanEvent(JSONObject().put("text", "ble_scan_start").put("reason", reason))
        handler.removeCallbacks(pre30Refresh)
        handler.postDelayed(pre30Refresh, PRE_30MIN_REFRESH_MS)
        handler.removeCallbacks(healthCheck)
        handler.postDelayed(healthCheck, HEALTH_PERIOD_MS)
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        handler.removeCallbacks(retry)
        handler.removeCallbacks(pre30Refresh)
        if (!running) {
            runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
            return
        }
        running = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
        AppStatus.setBleNote("LE scan stopped")
    }

    fun release() {
        handler.removeCallbacks(healthCheck)
        stop()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(btReceiver) }
            receiverRegistered = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun handle(result: ScanResult) {
        val device = result.device
        val address = device.address ?: "unknown"
        val name = result.scanRecord?.deviceName ?: device.name
        val isTarget = isTarget(address, name)
        val record = result.scanRecord
        val payload = JSONObject()
            .put("address", address)
            .put("id", address)
            .put("name", name ?: JSONObject.NULL)
            .put("rssi", result.rssi)
            .put("txPower", txPowerOf(result, record))
            .put("scanRecordHex", Hex.bytesToHex(record?.bytes))
            .put("primaryPhy", phyName(result.primaryPhy))
            .put("secondaryPhy", phyName(result.secondaryPhy))
            .put("connectable", isConnectable(result))
            .put("is_target", isTarget)
            .put("advertisingSid", result.advertisingSid)
            .put("periodicAdvInterval", result.periodicAdvertisingInterval)
            .put("uuids", uuidArray(record))
            .put("source", "native")
        logger.write("scan", payload)
        AppStatus.noteBleAd()
        val now = System.currentTimeMillis()
        lastAdElapsed.set(SystemClock.elapsedRealtime())
        if (now - lastHealthyAdMs > 15_000L) {
            limiter.onScanHealthy()
            lastHealthyAdMs = now
        }
        val ad = LastAd(result.rssi, address, name, isTarget, now)
        lastAny.set(ad)
        if (isTarget) lastTarget.set(ad)
        onAdForPage(JSONObject().put("payload", payload).put("ts_wall_ms", now))
    }

    private fun isTarget(address: String, name: String?): Boolean {
        if (targetTokens.isEmpty()) return false
        val addr = address.lowercase(Locale.US)
        val n = name?.lowercase(Locale.US)
        return targetTokens.any { token ->
            token == addr || (n != null && (n == token || n.contains(token)))
        }
    }

    private fun txPowerOf(result: ScanResult, record: ScanRecord?): Any {
        val fromResult = result.txPower
        if (fromResult != ScanResult.TX_POWER_NOT_PRESENT) return fromResult
        val fromRecord = record?.txPowerLevel
        return if (fromRecord != null && fromRecord != Integer.MIN_VALUE) fromRecord else JSONObject.NULL
    }

    private fun isConnectable(result: ScanResult): Boolean {
        return if (Build.VERSION.SDK_INT >= 26) result.isConnectable else true
    }

    private fun phyName(phy: Int): String {
        return when (phy) {
            1 -> "1M"
            2 -> "2M"
            3 -> "CODED"
            else -> "phy_$phy"
        }
    }

    private fun uuidArray(record: ScanRecord?): JSONArray {
        val arr = JSONArray()
        record?.serviceUuids?.forEach { arr.put(it.toString()) }
        return arr
    }
}
