package org.bledf.app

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
import org.bledf.app.audio.MicRecorder
import org.bledf.app.ble.BleScanManager
import org.bledf.app.location.GpsLogger
import org.bledf.app.log.SessionLogger
import org.bledf.app.sensors.LatestOrientation
import org.bledf.app.sensors.PhoneSensorLogger
import org.bledf.app.upload.SessionUploader
import org.bledf.app.upload.SessionRotate
import org.bledf.app.upload.LeftoverSessions
import org.bledf.app.util.PhotoNames
import org.bledf.app.util.SessionIds
import org.bledf.app.wifi.WifiScanLogger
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

    private val binder = LocalBinder()
    private lateinit var logger: SessionLogger
    private val uploader = SessionUploader()
    private lateinit var rotator: SessionRotate<SessionLogger.SessionFiles>
    private var ble: BleScanManager? = null
    private var sensors: PhoneSensorLogger? = null
    private var gps: GpsLogger? = null
    private var wifi: WifiScanLogger? = null
    private var mic: MicRecorder? = null
    private val started = AtomicBoolean(false)
    @Volatile
    private var pageSink: PageSink? = null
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
        logger = SessionLogger(this)
        mic = MicRecorder(this, logger)
        rotator = buildRotator()
        startAsForeground()
        startIdleSession()
        ensureCollectors("service_create")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        handler.removeCallbacks(flush)
        handler.removeCallbacks(quietCheck)
        mic?.stop()
        closeCurrentAndUpload()
        ble?.release()
        sensors?.stop()
        gps?.stop()
        wifi?.stop()
        logger.shutdown()
        super.onDestroy()
    }

    fun setPageSink(sink: PageSink?) {
        pageSink = sink
    }

    fun setTargetFilter(filter: String) {
        ble?.setTargetFilter(filter)
    }

    fun requestScanRecover(reason: String = "page_recover") {
        ble?.requestRecover(reason)
    }

    fun micLevel01(): Double = mic?.level01() ?: 0.0

    fun micStatus(): String = mic?.status() ?: "idle"

    fun onPermissionsGranted() {
        handler.post {
            startAsForeground()
            ensureCollectors("permissions")
            ble?.restart("permissions")
            maybeStartMic()
        }
    }

    fun onActivityResumed() {
        handler.post {
            startAsForeground()
            ensureCollectors("resume")
            maybeStartMic()
            handler.removeCallbacks(quietCheck)
            if (ble?.isRunning() != true) {
                ble?.restart("resume_not_running")
            }
            handler.postDelayed(quietCheck, 5_000L)
        }
    }

    fun createPhotoFile(): File? {
        val dir = logger.current?.dir ?: return null
        return File(dir, PhotoNames.newJpegName())
    }

    fun onPhotoCaptured(file: File, ok: Boolean) {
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

    fun onPageSessionStarted(pageSessionId: String) {
        val linked = SessionIds.nativeLinked(pageSessionId)
        handler.post {
            rotateTo(linked, pageSessionId)
        }
    }

    fun onPageSessionStopped(@Suppress("UNUSED_PARAMETER") pageSessionId: String) {
        handler.post { startIdleSession() }
    }

    fun requestStopAndUpload() {
        handler.post { startIdleSession() }
    }

    fun currentSessionId(): String? = logger.current?.sessionId

    fun sessionsRoot(): java.io.File = logger.sessionsRoot

    fun requestUploadAll(onDone: ((Boolean, String) -> Unit)? = null) {
        handler.post {
            val ready = LeftoverSessions.prepareForUpload(
                LeftoverSessions.candidateDirs(logger.sessionsRoot),
                currentSessionId = logger.current?.sessionId
            )
            if (ready.isEmpty()) {
                AppStatus.setUploadState("no leftover sessions")
                onDone?.invoke(true, "Nothing waiting to upload")
                return@post
            }
            AppStatus.setUploadState("uploading ${ready.size} leftover session(s)")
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
                        onDone?.invoke(okAll.get(), summary)
                    }
                }
            }
        }
    }

    private fun ensureCollectors(reason: String) {
        if (ble == null) {
            ble = BleScanManager(this, logger, { rec ->
                bleQueue.add(rec)
                scheduleFlush()
            }, { ev -> enqueueEvent(ev) })
        }
        if (sensors == null) {
            sensors = PhoneSensorLogger(this, logger) { rec ->
                sensorQueue.add(rec)
                scheduleFlush()
            }
        }
        if (gps == null) gps = GpsLogger(this, logger)
        if (wifi == null) wifi = WifiScanLogger(this, logger)
        if (started.compareAndSet(false, true)) {
            ble?.start(reason)
        }
        sensors?.start()
        gps?.start()
        wifi?.start()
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
                        AppStatus.setUploadState(if (linked != null) "logging $id" else "logging")
                        maybeStartMic(newFiles.audio)
                        // Retry any non-200 leftover after a new idle is current, including
                        // the session we just closed. Never treat the live folder as leftover.
                        if (linked == null) {
                            uploadLeftovers(LeftoverSessions.candidateDirs(logger.sessionsRoot))
                        }
                    }
                }
            },
            upload = { files -> uploader.upload(files) },
            hasContent = { files -> LeftoverSessions.hasContent(files.dir) },
            newIdleId = { SessionIds.newNativeId() }
        )
    }

    private fun startIdleSession() {
        // Snapshot-and-upload first. startSession() alone would close the writer
        // and switch current, orphaning the live folder.
        rotator.closeAndUploadThenIdle()
    }

    private fun rotateTo(sessionId: String, linkedPageId: String) {
        rotator.rotateTo(sessionId, linkedPageId)
    }

    private fun closeCurrentAndUpload() {
        rotator.closeAndUpload()
    }

    private fun uploadLeftovers(dirs: List<File>) {
        val currentId = logger.current?.sessionId
        val ready = LeftoverSessions.prepareForUpload(dirs, currentSessionId = currentId)
        if (ready.isEmpty()) {
            AppStatus.setUploadState("no leftover sessions")
            return
        }
        AppStatus.setUploadState("uploading ${ready.size} leftover session(s)")
        ready.forEach { files ->
            uploader.upload(files)
        }
    }

    private fun maybeStartMic(file: File? = logger.current?.audio) {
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

    private fun enqueueEvent(payload: JSONObject) {
        eventQueue.add(JSONObject().put("payload", payload).put("ts_wall_ms", System.currentTimeMillis()))
        scheduleFlush()
    }

    private fun scheduleFlush() {
        if (!handler.hasCallbacks(flush)) {
            handler.postDelayed(flush, 50L)
        }
    }

    private fun flushQueues() {
        val sink = pageSink
        val bleBatch = drain(bleQueue, 80)
        val sensorBatch = drain(sensorQueue, 40)
        val eventBatch = drain(eventQueue, 20)
        if (sink == null) return
        if (bleBatch.isNotEmpty()) sink.send("ble", bleBatch)
        if (sensorBatch.isNotEmpty()) sink.send("sensors", sensorBatch)
        if (eventBatch.isNotEmpty()) sink.send("event", eventBatch)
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
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, BleDfApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(launch)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}
