package com.bledf.app

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.bledf.app.audio.MicRecorder
import com.bledf.app.audio.MicRouteMonitor
import com.bledf.app.ble.BleScanManager
import com.bledf.app.ble.BluetoothClassLookup
import com.bledf.app.ble.ClassicDiscoveryManager
import com.bledf.app.ble.LeAdsSplitCounter
import com.bledf.app.ble.GattRssiManager
import com.bledf.app.ble.LastTargetAdvert
import com.bledf.app.ble.TargetDeviceHolder
import com.bledf.app.ble.TargetDeviceInfo
import com.bledf.app.ble.TrainingDatasetCoordinator
import com.bledf.app.ble.asTrainingSink
import com.bledf.app.crash.bcStep
import com.bledf.app.location.GpsLogger
import com.bledf.app.log.SessionLogger
import com.bledf.app.recording.RecordingEffect
import com.bledf.app.recording.RecordingMachine
import com.bledf.app.recording.RecordingState
import com.bledf.app.recording.RecordingStep
import com.bledf.app.recording.StartPlan
import com.bledf.app.sensors.PhoneSensorLogger
import com.bledf.app.sensors.LatestOrientation
import com.bledf.app.upload.LeftoverSessions
import com.bledf.app.upload.SessionRotate
import com.bledf.app.upload.SessionUploader
import com.bledf.app.upload.UploadedSessionCleanup
import com.bledf.app.util.FlushPolicy
import com.bledf.app.util.PhotoNames
import com.bledf.app.util.SessionIds
import com.bledf.app.wifi.WifiScanLogger
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

class CollectorService : Service() {
    inner class LocalBinder : Binder() {
        fun service(): CollectorService = this@CollectorService
    }

    fun interface PageSink {
        fun send(kind: String, records: List<JSONObject>)
    }

    fun interface CloseUiSink {
        fun finishApp()
    }

    companion object {
        const val ACTION_CLOSE = "com.bledf.app.ACTION_CLOSE"
    }

    private val binder = LocalBinder()
    private lateinit var logger: SessionLogger
    private val uploader = SessionUploader()
    private lateinit var rotator: SessionRotate<SessionLogger.SessionFiles>
    private var ble: BleScanManager? = null
    private var classicDiscovery: ClassicDiscoveryManager? = null
    private val leAdsSplit = LeAdsSplitCounter()
    @Volatile
    private var classicDiscoveryEnabled = true
    private var training: TrainingDatasetCoordinator? = null
    private var gatt: GattRssiManager? = null
    @Volatile
    private var probeWritesEnabled = false
    private var sensors: PhoneSensorLogger? = null
    private var gps: GpsLogger? = null
    private var wifi: WifiScanLogger? = null
    private var mic: MicRecorder? = null
    private var micRoute: MicRouteMonitor? = null
    private val targetDeviceHolder = TargetDeviceHolder()
    private val collectorsShutdown = AtomicBoolean(false)
    @Volatile
    private var recordingState: RecordingState = RecordingState.Idle
    @Volatile
    private var pageSink: PageSink? = null
    @Volatile
    private var closeUiSink: CloseUiSink? = null
    private var pendingPageSessionId: String? = null
    private val bleQueue = ConcurrentLinkedQueue<JSONObject>()
    private val sensorQueue = ConcurrentLinkedQueue<JSONObject>()
    private val eventQueue = ConcurrentLinkedQueue<JSONObject>()
    private val flush = Runnable { flushQueues() }
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val quietCheck = Runnable {
        ble?.restartIfQuiet("resume_quiet", 5_000L)
    }

    override fun onCreate() {
        super.onCreate()
        bcStep("service_create")
        logger = SessionLogger(this)
        logger.setTargetDeviceProvider { targetDeviceHolder.get() }
        mic = MicRecorder(this, logger)
        micRoute = MicRouteMonitor(this, logger).also { it.start() }
        rotator = buildRotator()
        applyStep(RecordingMachine.onServiceIdle())
        startAsForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        bcStep("service_start_command", intent?.action ?: "")
        startAsForeground()
        if (intent?.action == ACTION_CLOSE) {
            handler.post { requestClose(fromUser = true) }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        bcStep("service_task_removed")
        super.onTaskRemoved(rootIntent)
        handler.post { requestClose(fromUser = false) }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        bcStep("service_destroy")
        shutdownCollectors(stopService = false)
        logger.shutdown()
        super.onDestroy()
    }

    fun setPageSink(sink: PageSink?) {
        pageSink = sink
    }

    fun setCloseUiSink(sink: CloseUiSink?) {
        closeUiSink = sink
    }

    fun recordingState(): RecordingState = recordingState

    fun isRecording(): Boolean = recordingState is RecordingState.Recording

    fun setTargetFilter(filter: String) {
        bcStep("device_selected", filter.take(80))
        ble?.setTargetFilter(filter)
        gatt?.onTargetChanged()
    }

    fun setTargetDevice(json: String) {
        handler.post {
            runCatching {
                val obj = JSONObject(json)
                val base = TargetDeviceInfo(
                    name = obj.optString("name").ifBlank { null },
                    address = obj.optString("address").ifBlank { null },
                    type = obj.optString("type", "other"),
                    deviceClassMajor = null,
                    deviceClassMinor = null,
                    deviceClass = null,
                )
                val info = BluetoothClassLookup.enrich(this, base)
                targetDeviceHolder.set(info)
                val tokens = listOfNotNull(info.name, info.address).filter { it.isNotBlank() }
                if (tokens.isNotEmpty()) {
                    ble?.setTargetFilter(tokens.joinToString("\n"))
                }
                gatt?.onTargetChanged()
                training?.logTrainingEvent(
                    "target_device_selected",
                    linkedMapOf(
                        "name" to (info.name ?: ""),
                        "address" to (info.address ?: ""),
                        "type" to info.normalizedType(),
                        "device_class_major" to info.deviceClassMajor,
                        "device_class_minor" to info.deviceClassMinor,
                        "device_class" to info.deviceClass,
                    ),
                )
                bcStep("target_device_selected", "${info.normalizedType()}:${info.address?.takeLast(8) ?: "?"}")
            }
        }
    }

    fun setTargetDeviceType(type: String) {
        handler.post {
            val cur = targetDeviceHolder.get()
            val next = cur.copy(type = type)
            targetDeviceHolder.set(BluetoothClassLookup.enrich(this, next))
            bcStep("target_device_type", type.take(16))
            training?.logTrainingEvent(
                "target_device_type",
                mapOf("type" to targetDeviceHolder.get().normalizedType()),
            )
        }
    }

    fun targetDeviceSummary(): String {
        val d = targetDeviceHolder.get()
        if (!d.isSet()) return ""
        val tail = d.address?.takeLast(8) ?: "?"
        return "${d.name ?: "(no name)"} · ${d.normalizedType()} · …$tail"
    }

    fun setRssiMode(mode: String) {
        val next = if (mode.equals("gatt", ignoreCase = true)) "gatt" else "passive"
        handler.post {
            val coord = training ?: return@post
            val prev = coord.currentRssiMode()
            if (prev == next) return@post
            coord.logModeChange(prev, next)
            if (next == "gatt") gatt?.setModeGatt() else gatt?.setModePassive()
        }
    }

    fun setProbeWrites(enabled: Boolean) {
        probeWritesEnabled = enabled
        bcStep("gatt_probe_writes", if (enabled) "on" else "off")
    }

    fun requestScanRecover(reason: String = "page_recover") {
        ble?.requestRecover(reason)
    }

    fun setClassicDiscoveryEnabled(enabled: Boolean) {
        classicDiscoveryEnabled = enabled
        AppStatus.setClassicNote(if (enabled) "classic enabled" else "classic disabled (A/B)")
        classicDiscovery?.syncWithScanState("toggle")
    }

    fun classicDiscoveryEnabled(): Boolean = classicDiscoveryEnabled

    fun leAdsSplitRates(): com.bledf.app.ble.LeAdsSplitRates = leAdsSplit.snapshot()

    fun micLevel01(): Double = mic?.level01() ?: 0.0

    fun micStatus(): String = mic?.status() ?: "idle"

    fun onPermissionsGranted() {
        handler.post {
            if (collectorsShutdown.get()) return@post
            startAsForeground()
            ensureIdleBle("permissions")
        }
    }

    fun onActivityResumed() {
        handler.post {
            if (collectorsShutdown.get()) return@post
            startAsForeground()
            ensureIdleBle("resume")
            handler.removeCallbacks(quietCheck)
            if (ble?.isRunning() != true) ble?.restart("resume_not_running")
            handler.postDelayed(quietCheck, 5_000L)
        }
    }

    fun requestStartRecording(
        pageSessionId: String? = null,
        onApplied: ((String?) -> Unit)? = null,
    ) {
        handler.post {
            if (collectorsShutdown.get()) {
                onApplied?.let { cb -> handler.post { cb(null) } }
                return@post
            }
            when (
                val plan = RecordingMachine.planStart(
                    recordingState,
                    pageSessionId,
                    SessionIds.newNativeId(),
                    System.currentTimeMillis(),
                )
            ) {
                null -> onApplied?.let { cb -> handler.post { cb(null) } }
                StartPlan.NoOp -> {
                    val sid = RecordingMachine.activeNativeSessionId(recordingState)
                    onApplied?.let { cb -> handler.post { cb(sid) } }
                }
                is StartPlan.Begin -> {
                    pendingPageSessionId = plan.linkedPageId
                    val step = RecordingMachine.recordingStepForBegin(plan) ?: run {
                        onApplied?.let { cb -> handler.post { cb(null) } }
                        return@post
                    }
                    applyStep(step)
                    onApplied?.let { cb -> handler.post { cb(plan.nativeSessionId) } }
                }
            }
        }
    }

    fun requestStopRecording() {
        handler.post {
            val step = RecordingMachine.stopRecording(recordingState) ?: return@post
            applyStep(step)
        }
    }

    fun requestClose(fromUser: Boolean = true) {
        bcStep("service_close", if (fromUser) "user" else "task")
        handler.post {
            if (collectorsShutdown.get()) return@post
            val hadSession = recordingState is RecordingState.Recording ||
                recordingState is RecordingState.Stopping
            recordingState = RecordingState.Closing
            AppStatus.setRecordingLabel(RecordingMachine.displayLabel(recordingState))
            if (hadSession) {
                stopRecordingCollectors()
                rotator.closeAndUpload { handler.post { shutdownCollectors(stopService = true) } }
            } else {
                shutdownCollectors(stopService = true)
            }
        }
    }

    fun onPageSessionStarted(pageSessionId: String) {
        requestStartRecording(pageSessionId)
    }

    fun onPageSessionStopped(@Suppress("UNUSED_PARAMETER") pageSessionId: String) {
        requestStopRecording()
    }

    fun requestStopAndUpload() {
        requestStopRecording()
    }

    fun createPhotoFile(): File? {
        if (recordingState !is RecordingState.Recording) return null
        val dir = logger.current?.dir ?: return null
        return File(dir, PhotoNames.newJpegName())
    }

    fun onPhotoCaptured(file: File, ok: Boolean) {
        if (recordingState !is RecordingState.Recording) return
        if (!ok || !file.exists() || file.length() == 0L) {
            if (file.exists() && file.length() == 0L) runCatching { file.delete() }
            val payload = JSONObject()
                .put("text", if (ok) "photo_failed" else "photo_canceled")
                .put("message", if (ok) "no image data" else "canceled")
            logger.write("event", payload)
            enqueueEvent(payload)
            return
        }
        val ad = ble?.lastTargetOrAny()
        val payload = LatestOrientation.toJson()
            .put("text", "photo_saved")
            .put("filename", file.name)
            .put("bytes", file.length())
            .put("target_rssi", ad?.rssi ?: JSONObject.NULL)
            .put("target_address", ad?.address ?: JSONObject.NULL)
            .put("target_name", ad?.name ?: JSONObject.NULL)
            .put("target_is_target", ad?.isTarget ?: JSONObject.NULL)
        logger.write("photo", payload)
        enqueueEvent(payload)
    }

    fun currentSessionId(): String? = logger.current?.sessionId

    fun sessionsRoot(): File = logger.sessionsRoot

    fun requestUploadAll(onDone: ((Boolean, String) -> Unit)? = null) {
        handler.post {
            purgeUploadedSessions()
            uploadLeftovers(onDone)
        }
    }

    private fun applyStep(step: RecordingStep) {
        recordingState = step.state
        AppStatus.setRecordingLabel(RecordingMachine.displayLabel(step.state))
        step.effects.forEach { executeEffect(it) }
    }

    private fun executeEffect(effect: RecordingEffect) {
        when (effect) {
            RecordingEffect.EnsureIdleScan -> enterIdleCollectors()
            RecordingEffect.StartRecordingCollectors -> startRecordingCollectors()
            RecordingEffect.StopRecordingCollectors -> stopRecordingCollectors()
            RecordingEffect.StartSession -> {
                val id = (recordingState as? RecordingState.Recording)?.sessionId
                    ?: SessionIds.newNativeId()
                val linked = pendingPageSessionId
                rotator.startFresh(id, linked)
                pendingPageSessionId = null
            }
            RecordingEffect.CloseUploadSession -> {
                rotator.closeAndUpload {
                    handler.post {
                        notifyPageRecording(false)
                        val follow = RecordingMachine.stopComplete(recordingState)
                        if (follow != null) applyStep(follow)
                    }
                }
            }
            RecordingEffect.UploadLeftovers -> uploadLeftovers(null)
            RecordingEffect.StopScanAndGatt -> {
                gatt?.setRecordingActive(false)
                gatt?.release()
                gatt = null
                classicDiscovery?.release()
                classicDiscovery = null
                ble?.release()
                ble = null
                training = null
            }
            RecordingEffect.StopForegroundAndSelf -> shutdownCollectors(stopService = true)
        }
    }

    private fun enterIdleCollectors() {
        ble?.setSessionLogging(false)
        sensors?.sessionLogging = false
        ensureIdleBle("idle")
        sensors?.start()
        gatt?.setRecordingActive(false)
    }

    private fun startRecordingCollectors() {
        ble?.setSessionLogging(true)
        sensors?.sessionLogging = true
        if (training == null) {
            training = TrainingDatasetCoordinator(logger.asTrainingSink(), targetDeviceHolder)
        }
        ensureGatt()
        gps?.start()
        wifi?.start()
        gatt?.setRecordingActive(true)
        maybeStartMic()
    }

    private fun stopRecordingCollectors() {
        mic?.stop()
        sensors?.sessionLogging = false
        ble?.setSessionLogging(false)
        gps?.stop()
        wifi?.stop()
        gatt?.setRecordingActive(false)
    }

    private fun notifyPageRecording(started: Boolean) {
        val sink = pageSink ?: return
        val sid = currentSessionId() ?: ""
        val payload = JSONObject()
            .put("text", if (started) "native_recording_started" else "native_recording_stopped")
            .put("session_id", sid)
        sink.send("event", listOf(JSONObject().put("payload", payload).put("ts_wall_ms", System.currentTimeMillis())))
    }

    private fun ensureIdleBle(reason: String) {
        if (collectorsShutdown.get()) return
        if (ble == null) {
            ble = BleScanManager(
                this,
                logger,
                { rec -> enqueueBlePageRecord(rec) },
                { ev -> handler.post { enqueueEvent(ev) } },
                training,
            ).also { scan ->
                scan.onLeAdObserved = { during ->
                    leAdsSplit.noteAd(during)
                    val rates = leAdsSplit.snapshot()
                    AppStatus.setLeAdsSplitRates(rates.duringDiscovery, rates.notDuringDiscovery)
                }
            }
        }
        ensureClassicDiscovery()
        ble?.classicDiscoveryActiveProbe = { classicDiscovery?.isDiscoveryActive() == true }
        if (sensors == null) {
            sensors = PhoneSensorLogger(this, logger) { rec ->
                sensorQueue.add(rec)
                handler.post { scheduleFlush() }
            }
        }
        if (gps == null) gps = GpsLogger(this, logger)
        if (wifi == null) wifi = WifiScanLogger(this, logger)
        ble?.start(reason)
        classicDiscovery?.syncWithScanState(reason)
    }

    private fun ensureClassicDiscovery() {
        if (classicDiscovery != null) return
        classicDiscovery = ClassicDiscoveryManager(
            context = this,
            logger = logger,
            leSplit = leAdsSplit,
            onClassicForPage = { rec -> enqueueBlePageRecord(rec) },
            targetTokens = { ble?.targetTokens() ?: emptySet() },
            scanActive = { ble != null && !collectorsShutdown.get() },
            classicEnabled = { classicDiscoveryEnabled },
            sessionLogging = { ble?.sessionLogging == true },
        )
        AppStatus.setClassicNote(if (classicDiscoveryEnabled) "classic enabled" else "classic disabled (A/B)")
    }

    private fun ensureGatt() {
        if (gatt != null) return
        val coord = training ?: return
        gatt = GattRssiManager(
            context = this,
            logger = logger,
            training = coord,
            scanLookup = object : GattRssiManager.ScanLookup {
                override fun targetTokens(): Set<String> = ble?.targetTokens() ?: emptySet()
                override fun pickedAddress(): String? =
                    targetDeviceHolder.get().address ?: ble?.pickedAddress
                override fun lastTargetAdvert(): LastTargetAdvert? = ble?.lastTargetAdvert()
            },
            probeWrites = { probeWritesEnabled },
            recordingActive = { recordingState is RecordingState.Recording },
            onPageRecord = { rec -> enqueueBlePageRecord(rec) },
            publishUi = { task -> handler.post(task) },
        ).also { it.start() }
    }

    private fun buildRotator(): SessionRotate<SessionLogger.SessionFiles> {
        return SessionRotate(
            snapshotAndClose = { done ->
                mic?.stop()
                logger.snapshotAndClose { files, _ -> done(files) }
            },
            start = { id, linked ->
                logger.startSession(id, linked) { newFiles ->
                    handler.post {
                        AppStatus.setUploadState("logging $id")
                        maybeStartMic(newFiles.audio)
                        AppStatus.setSessionId(id)
                        notifyPageRecording(true)
                    }
                }
            },
            upload = { files -> uploader.upload(files) },
            hasContent = { files -> LeftoverSessions.hasContent(files.dir) },
            newIdleId = { SessionIds.newNativeId() },
        )
    }

    private fun maybeStartMic(file: File? = logger.current?.audio) {
        if (recordingState !is RecordingState.Recording) return
        if (collectorsShutdown.get()) return
        val rec = mic ?: return
        if (file == null) return
        if (!rec.hasPermission()) return
        if (rec.status() == "recording") return
        rec.start(file)
    }

    private fun startAsForeground() {
        var types = 0
        if (granted(Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        if (granted(Manifest.permission.BLUETOOTH_SCAN)) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        if (granted(Manifest.permission.RECORD_AUDIO)) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (types == 0) {
            types = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        startForeground(BleDfApp.NOTIFICATION_ID, notification(), types)
    }

    private fun granted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun purgeUploadedSessions() {
        UploadedSessionCleanup.purgeUploaded(logger.sessionsRoot, logger.current?.sessionId)
    }

    private fun uploadLeftovers(onDone: ((Boolean, String) -> Unit)?) {
        purgeUploadedSessions()
        val ready = LeftoverSessions.prepareForUpload(
            LeftoverSessions.candidateDirs(logger.sessionsRoot),
            currentSessionId = logger.current?.sessionId,
        )
        if (ready.isEmpty()) {
            AppStatus.setUploadState("no leftover sessions")
            onDone?.invoke(true, "Nothing waiting to upload")
            return
        }
        AppStatus.setUploadState("uploading ${ready.size} leftover session(s)")
        if (onDone == null) {
            ready.forEach { files -> uploader.upload(files) }
            return
        }
        val remaining = java.util.concurrent.atomic.AtomicInteger(ready.size)
        val okAll = java.util.concurrent.atomic.AtomicBoolean(true)
        val msgs = java.util.concurrent.ConcurrentLinkedQueue<String>()
        ready.forEach { files ->
            uploader.upload(files) { ok, last ->
                if (!ok) okAll.set(false)
                msgs.add(last)
                if (remaining.decrementAndGet() == 0) {
                    val summary = if (okAll.get()) {
                        "Uploaded ${ready.size} session(s)"
                    } else {
                        msgs.joinToString("; ")
                    }
                    AppStatus.setUploadState(summary)
                    onDone.invoke(okAll.get(), summary)
                }
            }
        }
    }

    private fun enqueueBlePageRecord(rec: JSONObject) {
        bleQueue.add(rec)
        val drop = FlushPolicy.excessBleToDrop(bleQueue.size)
        repeat(drop) { bleQueue.poll() }
        handler.post { scheduleFlush() }
    }

    private fun enqueueEvent(payload: JSONObject) {
        eventQueue.add(JSONObject().put("payload", payload).put("ts_wall_ms", System.currentTimeMillis()))
        scheduleFlush()
    }

    private fun scheduleFlush() {
        if (FlushPolicy.shouldScheduleFlush(handler.hasCallbacks(flush))) {
            handler.postDelayed(flush, FlushPolicy.FLUSH_INTERVAL_MS)
        }
    }

    private fun flushQueues() {
        trimBleBacklog()
        val sink = pageSink ?: return
        val bleBatch = drain(bleQueue, FlushPolicy.drainMax("ble"))
        val sensorBatch = drain(sensorQueue, FlushPolicy.drainMax("sensors"))
        val eventBatch = drain(eventQueue, FlushPolicy.drainMax("event"))
        if (bleBatch.isNotEmpty()) {
            bcStep("page_push", "ble:${bleBatch.size}")
            sink.send("ble", bleBatch)
        }
        if (sensorBatch.isNotEmpty()) {
            bcStep("page_push", "sensors:${sensorBatch.size}")
            sink.send("sensors", sensorBatch)
        }
        if (eventBatch.isNotEmpty()) {
            bcStep("page_push", "event:${eventBatch.size}")
            sink.send("event", eventBatch)
        }
        if (bleQueue.isNotEmpty() || sensorQueue.isNotEmpty() || eventQueue.isNotEmpty()) {
            scheduleFlush()
        }
    }

    private fun trimBleBacklog() {
        val drop = FlushPolicy.excessBleToDrop(bleQueue.size)
        repeat(drop) { bleQueue.poll() }
    }

    private fun shutdownCollectors(stopService: Boolean) {
        handler.removeCallbacks(flush)
        handler.removeCallbacks(quietCheck)
        if (!collectorsShutdown.compareAndSet(false, true)) {
            if (stopService) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                closeUiSink?.finishApp()
            }
            return
        }
        bcStep("service_shutdown")
        stopRecordingCollectors()
        rotator.closeAndUpload()
        gatt?.release()
        gatt = null
        classicDiscovery?.release()
        classicDiscovery = null
        ble?.release()
        ble = null
        training = null
        sensors?.stop()
        sensors = null
        gps?.stop()
        gps = null
        wifi?.stop()
        wifi = null
        micRoute?.stop()
        if (stopService) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            closeUiSink?.finishApp()
        }
    }

    private fun drain(q: ConcurrentLinkedQueue<JSONObject>, max: Int): List<JSONObject> {
        val out = ArrayList<JSONObject>(minOf(max, q.size))
        while (out.size < max) {
            val item = q.poll() ?: break
            out.add(item)
        }
        return out
    }

    private fun notification(): Notification {
        val launch = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val close = PendingIntent.getService(
            this,
            1,
            Intent(this, CollectorService::class.java).setAction(ACTION_CLOSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_STOP_RECORDING, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, BleDfApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(RecordingMachine.displayLabel(recordingState))
            .setContentIntent(launch)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.stop_recording), stop)
            .addAction(0, getString(R.string.close_app), close)
            .build()
    }
}