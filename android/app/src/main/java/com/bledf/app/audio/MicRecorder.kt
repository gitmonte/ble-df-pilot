package com.bledf.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.bledf.app.AppStatus
import com.bledf.app.log.SessionLogger
import com.bledf.app.util.WavPcm
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.sqrt

class MicRecorder(
    private val context: Context,
    private val logger: SessionLogger
) {
    private val lock = Any()
    private val rmsScaled = AtomicInteger(0)
    @Volatile
    private var running = false
    @Volatile
    private var status = "idle"
    private var thread: Thread? = null

    fun level01(): Double = rmsScaled.get() / 10000.0

    fun status(): String = status

    fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun start(file: File) {
        stop()
        synchronized(lock) {
            if (!hasPermission()) {
                status = "no permission"
                AppStatus.setMicNote("mic off")
                logger.write(
                    "event",
                    JSONObject().put("text", "mic_unavailable").put("reason", "no_permission")
                )
                return
            }
            val minBuf = AudioRecord.getMinBufferSize(
                WavPcm.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                status = "bad buffer $minBuf"
                AppStatus.setMicNote("mic failed")
                logger.write(
                    "event",
                    JSONObject()
                        .put("text", "mic_unavailable")
                        .put("reason", "bad_buffer")
                        .put("min_buffer", minBuf)
                )
                return
            }
            val recorder = openRecorder(minBuf)
            if (recorder == null) {
                status = "init failed"
                AppStatus.setMicNote("mic failed")
                logger.write(
                    "event",
                    JSONObject().put("text", "mic_unavailable").put("reason", "init_failed")
                )
                return
            }
            try {
                if (file.exists()) file.delete()
                file.parentFile?.mkdirs()
                val raf = RandomAccessFile(file, "rw")
                raf.setLength(0)
                WavPcm.writeHeader(raf, 0)
                val startWall = System.currentTimeMillis()
                val startNs = SystemClock.elapsedRealtimeNanos()
                pinBuiltInMic(recorder)
                recorder.startRecording()
                running = true
                status = "recording"
                AppStatus.setMicNote("mic rec")
                logger.write(
                    "event",
                    JSONObject()
                        .put("text", "mic_start")
                        .put("sample_rate", WavPcm.SAMPLE_RATE)
                        .put("channels", WavPcm.CHANNELS)
                        .put("bits", WavPcm.BITS)
                        .put("format", "pcm_s16le")
                        .put("filename", file.name)
                        .put("started_at_wall_ms", startWall)
                        .put("started_at_elapsed_ns", startNs)
                )
                val bufSize = minBuf.coerceAtLeast(4096)
                thread = Thread({
                    recordLoop(recorder, raf, file, bufSize, startWall, startNs)
                }, "bledf-mic").apply {
                    isDaemon = true
                    start()
                }
            } catch (e: Exception) {
                running = false
                status = "error"
                AppStatus.setMicNote("mic failed")
                runCatching { recorder.release() }
                logger.write(
                    "event",
                    JSONObject()
                        .put("text", "mic_unavailable")
                        .put("reason", e.message ?: "exception")
                )
            }
        }
    }

    fun stop() {
        val t: Thread?
        synchronized(lock) {
            running = false
            t = thread
            thread = null
        }
        if (t == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Thread({
                runCatching { t.join(2000) }
            }, "bledf-mic-join").apply {
                isDaemon = true
                start()
            }
        } else {
            t.join(2000)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(minBuf: Int): AudioRecord? {
        val buf = minBuf.coerceAtLeast(WavPcm.SAMPLE_RATE)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val rec = try {
                AudioRecord(
                    source,
                    WavPcm.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    buf
                )
            } catch (_: Exception) {
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec
            }
            rec?.release()
        }
        return null
    }

    private fun recordLoop(
        recorder: AudioRecord,
        raf: RandomAccessFile,
        file: File,
        bufSize: Int,
        startWall: Long,
        startNs: Long
    ) {
        val buffer = ByteArray(bufSize)
        var dataBytes = 0L
        var zeroReads = 0
        try {
            while (running) {
                val n = recorder.read(buffer, 0, buffer.size)
                when (val step = MicReadLoop.afterRead(n, zeroReads)) {
                    is MicReadLoop.Step.Continue -> {
                        zeroReads = 0
                        raf.write(buffer, 0, n)
                        dataBytes += n.toLong()
                        updateRms(buffer, n)
                    }
                    is MicReadLoop.Step.SleepMs -> {
                        zeroReads++
                        Thread.sleep(step.ms)
                    }
                    is MicReadLoop.Step.Stop -> {
                        logger.write(
                            "event",
                            JSONObject()
                                .put("text", "mic_read_error")
                                .put("error_code", step.errorCode),
                        )
                        break
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                WavPcm.writeHeader(raf, dataBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                raf.close()
            } catch (_: Exception) {
            }
            try {
                recorder.stop()
            } catch (_: Exception) {
            }
            try {
                recorder.release()
            } catch (_: Exception) {
            }
            val stopWall = System.currentTimeMillis()
            val stopNs = SystemClock.elapsedRealtimeNanos()
            status = "idle"
            rmsScaled.set(0)
            AppStatus.setMicNote("mic idle")
            logger.write(
                "event",
                JSONObject()
                    .put("text", "mic_stop")
                    .put("filename", file.name)
                    .put("bytes", dataBytes)
                    .put("frames", dataBytes / 2)
                    .put("duration_ms", WavPcm.durationMs(dataBytes))
                    .put("started_at_wall_ms", startWall)
                    .put("started_at_elapsed_ns", startNs)
                    .put("stopped_at_wall_ms", stopWall)
                    .put("stopped_at_elapsed_ns", stopNs)
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun pinBuiltInMic(recorder: AudioRecord) {
        if (Build.VERSION.SDK_INT < 28) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val builtin = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (builtin != null) {
            recorder.preferredDevice = builtin
        }
    }

    private fun updateRms(buffer: ByteArray, bytes: Int) {
        val samples = bytes / 2
        if (samples <= 0) return
        var sum = 0.0
        var i = 0
        while (i + 1 < bytes) {
            val lo = buffer[i].toInt() and 0xff
            val hi = buffer[i + 1].toInt()
            val s = (hi shl 8) or lo
            val v = s.toShort().toDouble() / 32768.0
            sum += v * v
            i += 2
        }
        val rms = sqrt(sum / samples)
        rmsScaled.set(min(10000, (rms * 10000.0).toInt()))
    }
}
