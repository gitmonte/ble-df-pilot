// CEO addition — upload pending on-device crash reports on the next app launch.

package com.bledf.app.crash

import android.content.Context
import com.bledf.app.upload.MultipartUpload
import com.bledf.app.upload.UploadedSessionCleanup
import com.bledf.app.util.EmptyWav
import java.io.File

object CrashUploader {

    fun startOnLaunch(context: Context) {
        Thread({
            try {
                runPending(context)
            } catch (_: Throwable) {
            }
        }, "bledf-crash-upload").apply { isDaemon = true }.start()
    }

    private fun runPending(context: Context) {
        val dir = CrashHandler.crashDir(context)
        val versionLabel = readVersionLabel(context)
        val pending = CrashFiles.listPending(dir, max = 10)
        for (file in pending) {
            try {
                if (uploadOne(file, versionLabel)) {
                    CrashFiles.markSent(file)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun uploadOne(file: File, appVersion: String): Boolean {
        val sessionId = CrashFiles.sessionIdFor(file)
        val text = file.readText()
        val metadata = CrashFiles.buildMetadata(sessionId, appVersion)
        val records = CrashFiles.buildRecordsLine(file.name, text)
        val emptyWav = EmptyWav.sixteenKhzMono()
        val parts = listOf(
            MultipartUpload.Part.bytes("session_id", null, "text/plain; charset=utf-8", sessionId.toByteArray()),
            MultipartUpload.Part.bytes("metadata", "metadata.json", "application/json", metadata.toByteArray()),
            MultipartUpload.Part.bytes(
                "records",
                "records.jsonl",
                "application/x-ndjson",
                records.toByteArray(Charsets.UTF_8),
            ),
            MultipartUpload.Part.bytes("audio", "$sessionId.wav", "audio/wav", emptyWav),
        )
        val response = MultipartUpload.post(sessionId, parts)
        return UploadedSessionCleanup.isServerConfirmation(response, sessionId)
    }

    private fun readVersionLabel(context: Context): String {
        return try {
            val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
            "${pkg.versionName ?: "?"} (${pkg.longVersionCode})"
        } catch (_: Throwable) {
            "unknown"
        }
    }
}