package com.bledf.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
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
import com.bledf.app.AppStatus
import com.bledf.app.crash.bcStep
import com.bledf.app.log.SessionLogger
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ClassicDiscoveryManager(
    private val context: Context,
    private val logger: SessionLogger,
    private val leSplit: LeAdsSplitCounter,
    private val onClassicForPage: (JSONObject) -> Unit,
    private val targetTokens: () -> Set<String>,
    private val scanActive: () -> Boolean,
    private val classicEnabled: () -> Boolean,
    private val sessionLogging: () -> Boolean,
    private val gapMs: Long = ClassicDiscoveryScheduler.DEFAULT_GAP_MS,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    @Volatile
    private var discoveryActive = false
    private val cycle = AtomicInteger(0)
    private val discoveryStartedMs = AtomicReference(0L)
    private val receiverRegistered = AtomicBoolean(false)
    @Volatile
    private var released = false

    private val restartAfterGap = Runnable { maybeStartDiscovery("after_gap") }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> onDiscoveryStarted()
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> onDiscoveryFinished()
                BluetoothDevice.ACTION_FOUND, BluetoothDevice.ACTION_NAME_CHANGED -> onDeviceFound(intent)
            }
        }
    }

    fun isDiscoveryActive(): Boolean = discoveryActive

    fun syncWithScanState(reason: String = "sync") {
        handler.post {
            if (released) return@post
            if (ClassicDiscoveryScheduler.shouldRunDiscovery(scanActive(), classicEnabled())) {
                maybeStartDiscovery(reason)
            } else {
                stopDiscovery("disabled")
            }
        }
    }

    fun setEnabledAndSync(enabled: Boolean, reason: String = "toggle") {
        handler.post { syncWithScanState(reason) }
    }

    @SuppressLint("MissingPermission")
    fun release() {
        if (released) return
        released = true
        handler.removeCallbacks(restartAfterGap)
        stopDiscovery("release")
        if (receiverRegistered.compareAndSet(true, false)) {
            runCatching { context.unregisterReceiver(receiver) }
        }
        discoveryActive = false
        AppStatus.setClassicDiscoveryActive(false)
        bcStep("classic_discovery_release")
    }

    @SuppressLint("MissingPermission")
    private fun maybeStartDiscovery(reason: String) {
        if (released) return
        if (!ClassicDiscoveryScheduler.shouldRunDiscovery(scanActive(), classicEnabled())) {
            stopDiscovery("not_active")
            return
        }
        val ad = adapter
        if (ad == null) {
            AppStatus.setClassicNote("no Bluetooth adapter")
            return
        }
        if (!hasScanPermission()) {
            AppStatus.setClassicNote("need Nearby devices permission")
            logDiscoveryEvent("need_permission", null)
            return
        }
        if (!ad.isEnabled) {
            AppStatus.setClassicNote("Bluetooth is off")
            return
        }
        if (ad.isDiscovering) return
        if (!registerReceiverIfNeeded()) return
        try {
            val ok = ad.startDiscovery()
            if (!ok) {
                AppStatus.setClassicNote("classic discovery start failed")
                scheduleRestart("start_failed")
            } else {
                AppStatus.setClassicNote("classic discovery running")
                bcStep("classic_discovery_start", reason.take(40))
            }
        } catch (e: SecurityException) {
            AppStatus.setClassicNote("classic discovery denied")
            logDiscoveryEvent("security", e.message)
        } catch (e: Exception) {
            AppStatus.setClassicNote("classic discovery error")
            logDiscoveryEvent("error", e.message)
            scheduleRestart("exception")
        }
    }

  @SuppressLint("MissingPermission")
    private fun stopDiscovery(reason: String) {
        handler.removeCallbacks(restartAfterGap)
        val ad = adapter
        if (ad != null && hasScanPermission()) {
            runCatching { if (ad.isDiscovering) ad.cancelDiscovery() }
        }
        if (discoveryActive) {
            discoveryActive = false
            AppStatus.setClassicDiscoveryActive(false)
            bcStep("classic_discovery_stop", reason.take(40))
        }
    }

    private fun onDiscoveryStarted() {
        discoveryActive = true
        AppStatus.setClassicDiscoveryActive(true)
        val c = cycle.incrementAndGet()
        discoveryStartedMs.set(System.currentTimeMillis())
        logDiscoveryEvent("started", null, c)
    }

    @SuppressLint("MissingPermission")
    private fun onDiscoveryFinished() {
        discoveryActive = false
        AppStatus.setClassicDiscoveryActive(false)
        val finishedCycle = cycle.get()
        val started = discoveryStartedMs.get()
        val duration = if (started > 0L) System.currentTimeMillis() - started else 0L
        val totals = leSplit.peekTotals()
        val rates = leSplit.snapshot()
        logDiscoveryEvent("finished", "duration_ms=$duration", finishedCycle)
        if (sessionLogging()) {
            writeCycleSummary(finishedCycle, duration, rates, totals)
        }
        leSplit.cycleTotalsAndReset()
        scheduleRestart("finished")
    }

    @SuppressLint("MissingPermission")
    private fun onDeviceFound(intent: Intent) {
        val device = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return
        val address = device.address ?: return
        val rssiShort = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, ClassicFoundExtras.RSSI_UNKNOWN)
        val nameExtra = intent.getStringExtra(BluetoothDevice.EXTRA_NAME)
        val btClass: BluetoothClass? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_CLASS, BluetoothClass::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_CLASS)
        } ?: device.bluetoothClass
        val major = btClass?.majorDeviceClass
        val deviceClass = btClass?.deviceClass
        val bond = if (hasConnectPermission()) device.bondState else BluetoothDevice.BOND_NONE
        val deviceType = if (hasConnectPermission()) device.type else BluetoothDevice.DEVICE_TYPE_UNKNOWN
        val snapshot = ClassicFoundExtras.parse(
            address = address,
            rssiShort = rssiShort,
            nameFromDevice = if (hasConnectPermission()) device.name else null,
            nameExtra = nameExtra,
            majorClass = major,
            deviceClass = deviceClass,
            deviceType = deviceType,
            bondState = bond,
        )
        val tokens = targetTokens()
        val isTarget = BleTargetMatcher.isTarget(tokens, address, snapshot.name)
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        val cyc = cycle.get()
        if (sessionLogging()) {
            logger.writeClassicLine(
                ClassicStreamRecord.serializeFound(
                    wallMs = wall,
                    elapsedNs = elapsed,
                    snapshot = snapshot,
                    discoveryCycle = cyc,
                    sessionId = logger.current?.sessionId,
                ),
            )
        }
        val payload = JSONObject()
            .put("address", address)
            .put("id", address)
            .put("name", snapshot.name ?: JSONObject.NULL)
            .put("rssi", snapshot.rssi ?: JSONObject.NULL)
            .put("is_target", isTarget)
            .put("source", "classic")
            .put("bt_classic", true)
            .put("has_classic", true)
            .put("major_class", major ?: JSONObject.NULL)
            .put("device_class", deviceClass ?: JSONObject.NULL)
            .put("device_class_label", BluetoothClassLabels.majorLabel(major) ?: JSONObject.NULL)
            .put("bond_state", bond)
            .put("discovery_cycle", cyc)
        val envelope = JSONObject().put("payload", payload).put("ts_wall_ms", wall)
        onClassicForPage(envelope)
    }

    private fun scheduleRestart(reason: String) {
        if (released) return
        if (!ClassicDiscoveryScheduler.shouldRunDiscovery(scanActive(), classicEnabled())) return
        val delay = ClassicDiscoveryScheduler.delayAfterFinishedMs(gapMs)
        handler.removeCallbacks(restartAfterGap)
        handler.postDelayed(restartAfterGap, delay)
        bcStep("classic_discovery_restart_scheduled", "${delay}ms:$reason")
    }

    private fun registerReceiverIfNeeded(): Boolean {
        if (receiverRegistered.get()) return true
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            receiverRegistered.set(true)
            true
        } catch (e: Exception) {
            AppStatus.setClassicNote("classic receiver failed")
            false
        }
    }

    private fun hasScanPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun hasConnectPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun logDiscoveryEvent(event: String, detail: String?, cycleOverride: Int? = null) {
        if (!sessionLogging()) return
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        logger.writeClassicLine(
            ClassicStreamRecord.serializeDiscoveryEvent(
                wallMs = wall,
                elapsedNs = elapsed,
                event = event,
                discoveryCycle = cycleOverride ?: cycle.get(),
                sessionId = logger.current?.sessionId,
                detail = detail,
            ),
        )
    }

    private fun writeCycleSummary(
        discoveryCycle: Int,
        durationMs: Long,
        rates: LeAdsSplitRates,
        totals: LeAdsSplitTotals,
    ) {
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        logger.writeClassicLine(
            ClassicStreamRecord.serializeCycleSummary(
                wallMs = wall,
                elapsedNs = elapsed,
                discoveryCycle = discoveryCycle,
                durationMs = durationMs,
                leDuring = rates.duringDiscovery,
                leNotDuring = rates.notDuringDiscovery,
                leDuringCount = totals.duringDiscovery,
                leNotDuringCount = totals.notDuringDiscovery,
                sessionId = logger.current?.sessionId,
            ),
        )
    }
}