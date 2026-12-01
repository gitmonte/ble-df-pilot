package org.bledf.app.log

import android.content.Context
import android.os.SystemClock
import org.bledf.app.AppStatus
import org.bledf.app.BuildConfig
import org.bledf.app.util.WavPcm
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class SessionLogger(private val context: Context) {
    data class SessionFiles(
        val sessionId: String,
        val dir: File,
        val records: File,
        val metadata: File,
        val audio: File,
        val linkedPageId: String?
    ) {
        fun photoFiles(): List<File> {
            if (!dir.isDirectory) return emptyList()
            return dir.listFiles { f ->
                f.isFile && f.length() > 0L && f.name.endsWith(".jpg", ignoreCase = true)
            }?.sortedBy { it.name } ?: emptyList()
        }
    }

    private val io: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bledf-log").apply { isDaemon = true }
    }
    private val recordCount = AtomicLong(0)
    private var startedAtMs: Long = 0L
    private var writer: BufferedWriter? = null
    @Volatile
    var current: SessionFiles? = null
        private set

    val sessionsRoot: File
        get() = File(context.filesDir, "sessions").also { it.mkdirs() }

    fun startSession(sessionId: String, linkedPageId: String? = null, onReady: ((SessionFiles) -> Unit)? = null) {
        io.execute {
            closeWriter()
            val dir = File(sessionsRoot, sessionId).also { it.mkdirs() }
            val files = SessionFiles(
                sessionId = sessionId,
                dir = dir,
                records = File(dir, "records.jsonl"),
                metadata = File(dir, "metadata.json"),
                audio = File(dir, "$sessionId.wav"),
                linkedPageId = linkedPageId
            )
            writer = BufferedWriter(FileWriter(files.records, true))
            recordCount.set(0)
            startedAtMs = System.currentTimeMillis()
            current = files
            AppStatus.setSessionId(sessionId)
            writeMetadataLocked(files, stopped = false)
            onReady?.invoke(files)
        }
    }

    fun write(type: String, payload: JSONObject, extra: JSONObject? = null) {
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        io.execute {
            val files = current ?: return@execute
            val rec = JSONObject()
            rec.put("ts_wall_ms", wall)
            rec.put("elapsed_realtime_ns", elapsed)
            rec.put("source", "native")
            rec.put("type", type)
            rec.put("payload", payload)
            rec.put("session_id", files.sessionId)
            if (extra != null) {
                val keys = extra.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    rec.put(k, extra.get(k))
                }
            }
            writer?.apply {
                write(rec.toString())
                write("\n")
            }
            val n = recordCount.incrementAndGet()
            if (n % 200L == 0L) {
                writer?.flush()
                writeMetadataLocked(files, stopped = false)
            }
        }
    }

    fun snapshotAndClose(done: (SessionFiles?, Long) -> Unit) {
        io.execute {
            val files = current
            if (files == null) {
                done(null, 0L)
                return@execute
            }
            writer?.flush()
            closeWriter()
            val count = recordCount.get()
            writeMetadataLocked(files, stopped = true, countOverride = count)
            current = null
            done(files, count)
        }
    }

    fun currentCount(): Long = recordCount.get()

    fun shutdown() {
        io.shutdown()
        io.awaitTermination(3, TimeUnit.SECONDS)
        closeWriter()
    }

    private fun writeMetadataLocked(files: SessionFiles, stopped: Boolean, countOverride: Long? = null) {
        val meta = JSONObject()
        meta.put("session_id", files.sessionId)
        meta.put("linked_session_id", files.linkedPageId ?: JSONObject.NULL)
        meta.put("source", "native")
        meta.put("app_version", BuildConfig.VERSION_NAME)
        meta.put("started_at_phone_ms", startedAtMs)
        meta.put("stopped_at_phone_ms", if (stopped) System.currentTimeMillis() else JSONObject.NULL)
        meta.put("record_count", countOverride ?: recordCount.get())
        meta.put(
            "collects",
            org.json.JSONArray(listOf("ble", "sensors", "gps", "wifi", "audio", "photos"))
        )
        meta.put("audio_filename", files.audio.name)
        meta.put("audio_sample_rate", WavPcm.SAMPLE_RATE)
        meta.put("audio_channels", WavPcm.CHANNELS)
        meta.put("audio_bits", WavPcm.BITS)
        val photos = files.photoFiles().map { it.name }
        meta.put("photos", org.json.JSONArray(photos))
        files.metadata.writeText(meta.toString())
    }

    private fun closeWriter() {
        try {
            writer?.flush()
            writer?.close()
        } catch (_: Exception) {
        }
        writer = null
    }
}
