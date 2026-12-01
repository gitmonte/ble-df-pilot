package org.bledf.app.wifi

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.bledf.app.AppStatus
import org.bledf.app.log.SessionLogger
import org.json.JSONArray
import org.json.JSONObject

class WifiScanLogger(
    private val context: Context,
    private val logger: SessionLogger
) {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    private var running = false
    @Volatile
    private var awaiting = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) return
            val updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
            awaiting = false
            logResults(updated, startedOk = true)
            AppStatus.noteWifiScan()
            scheduleNext(if (updated) 300L else 2000L)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        context.registerReceiver(receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        logger.write("event", JSONObject().put("text", "wifi_scan_loop_start"))
        requestScan()
    }

    fun stop() {
        running = false
        handler.removeCallbacksAndMessages(null)
        runCatching { context.unregisterReceiver(receiver) }
        awaiting = false
    }

    @SuppressLint("MissingPermission")
    private fun requestScan() {
        if (!running) return
        if (!wifi.isWifiEnabled) {
            logger.write(
                "wifi_scan",
                JSONObject()
                    .put("ok", false)
                    .put("failed", true)
                    .put("throttled", false)
                    .put("reason", "wifi_disabled")
                    .put("networks", JSONArray())
            )
            scheduleNext(3000L)
            return
        }
        awaiting = true
        val ok = try {
            @Suppress("DEPRECATION")
            wifi.startScan()
        } catch (e: Exception) {
            logger.write(
                "wifi_scan",
                JSONObject()
                    .put("ok", false)
                    .put("failed", true)
                    .put("throttled", false)
                    .put("reason", e.message ?: "exception")
                    .put("networks", JSONArray())
            )
            awaiting = false
            scheduleNext(2000L)
            return
        }
        if (!ok) {
            awaiting = false
            logger.write(
                "wifi_scan",
                JSONObject()
                    .put("ok", false)
                    .put("failed", true)
                    .put("throttled", true)
                    .put("reason", "startScan_false")
                    .put("networks", JSONArray())
            )
            AppStatus.noteWifiScan()
            scheduleNext(2000L)
        } else {
            handler.postDelayed({
                if (running && awaiting) {
                    awaiting = false
                    logger.write(
                        "wifi_scan",
                        JSONObject()
                            .put("ok", false)
                            .put("failed", true)
                            .put("throttled", true)
                            .put("reason", "scan_timeout")
                            .put("networks", JSONArray())
                    )
                    scheduleNext(2000L)
                }
            }, 5000L)
        }
    }

    @SuppressLint("MissingPermission")
    private fun logResults(updated: Boolean, startedOk: Boolean) {
        val results = try {
            wifi.scanResults ?: emptyList()
        } catch (e: Exception) {
            logger.write(
                "wifi_scan",
                JSONObject()
                    .put("ok", false)
                    .put("failed", true)
                    .put("throttled", !updated)
                    .put("reason", e.message ?: "results_error")
                    .put("networks", JSONArray())
            )
            return
        }
        val networks = JSONArray()
        results.forEach { r ->
            networks.put(
                JSONObject()
                    .put("bssid", r.BSSID ?: JSONObject.NULL)
                    .put("ssid", r.SSID ?: JSONObject.NULL)
                    .put("rssi", r.level)
                    .put("frequency", r.frequency)
                    .put("channelWidth", channelWidthName(r.channelWidth))
                    .put("timestamp", r.timestamp)
                    .put("capabilities", r.capabilities ?: JSONObject.NULL)
            )
        }
        logger.write(
            "wifi_scan",
            JSONObject()
                .put("ok", startedOk && updated)
                .put("failed", !updated)
                .put("throttled", !updated)
                .put("reason", if (updated) "ok" else "results_not_updated")
                .put("count", results.size)
                .put("networks", networks)
        )
    }

    private fun scheduleNext(delayMs: Long) {
        if (!running) return
        handler.postDelayed({ requestScan() }, delayMs)
    }

    private fun channelWidthName(width: Int): String {
        return when (width) {
            ScanResult.CHANNEL_WIDTH_20MHZ -> "20"
            ScanResult.CHANNEL_WIDTH_40MHZ -> "40"
            ScanResult.CHANNEL_WIDTH_80MHZ -> "80"
            ScanResult.CHANNEL_WIDTH_160MHZ -> "160"
            ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> "80+80"
            else -> {
                if (Build.VERSION.SDK_INT >= 31 && width == ScanResult.CHANNEL_WIDTH_320MHZ) "320"
                else width.toString()
            }
        }
    }
}
