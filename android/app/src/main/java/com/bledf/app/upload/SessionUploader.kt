package com.bledf.app.upload

import com.bledf.app.AppStatus
import com.bledf.app.ble.ClassicStreamRecord
import com.bledf.app.ble.PairedRecordSchema
import com.bledf.app.log.SessionLogger
import com.bledf.app.util.EmptyWav
import com.bledf.app.util.PhotoNames
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class SessionUploader {
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bledf-upload").apply { isDaemon = true }
    }

    fun upload(files: SessionLogger.SessionFiles, retries: Int = 3, onDone: ((Boolean, String) -> Unit)? = null) {
        io.execute {
            var last = "not attempted"
            var ok = false
            repeat(retries) { attempt ->
                if (ok) return@repeat
                AppStatus.setUploadState("uploading ${files.sessionId} (${attempt + 1}/$retries)")
                val result = runCatching { post(files) }
                ok = result.getOrNull() == true
                last = if (ok) {
                    "uploaded ${files.sessionId}"
                } else {
                    val err = result.exceptionOrNull()?.message ?: "rejected"
                    if (attempt < retries - 1) Thread.sleep(2000L * (attempt + 1))
                    "upload failed: $err"
                }
            }
            AppStatus.setUploadState(last)
            File(files.dir, "upload-status.txt").writeText(if (ok) "200 $last" else last)
            if (ok) UploadedSessionCleanup.deleteUploadedBulk(files.dir)
            onDone?.invoke(ok, last)
        }
    }

    private fun post(files: SessionLogger.SessionFiles): Boolean {
        val metadataFile = files.metadata
        val recordsFile = files.records
        val metaText = if (metadataFile.exists()) metadataFile.readText() else ""
        val metaObj = JSONObject(metaText.ifBlank { "{}" })
        if (metaObj.optString("session_id") != files.sessionId) {
            throw IllegalStateException("metadata session_id mismatch")
        }
        val audioFile = if (files.audio.exists() && files.audio.length() > 0L) files.audio else null
        val emptyWav = if (audioFile == null) EmptyWav.sixteenKhzMono() else null
        val photos = files.photoFiles()
            .filter { PhotoNames.isSafeJpegName(it.name) }
        val parts = ArrayList<MultipartUpload.Part>()
        parts.add(
            MultipartUpload.Part.bytes(
                "session_id",
                null,
                "text/plain; charset=utf-8",
                files.sessionId.toByteArray(),
            )
        )
        parts.add(
            MultipartUpload.Part.file(
                "metadata",
                "metadata.json",
                "application/json",
                metadataFile,
                metadataFile.length(),
            )
        )
        val recordsLen = if (recordsFile.exists()) recordsFile.length() else 0L
        parts.add(
            MultipartUpload.Part.file(
                "records",
                "records.jsonl",
                "application/x-ndjson",
                recordsFile,
                recordsLen,
            )
        )
        val pairedFile = File(files.dir, PairedRecordSchema.FILENAME)
        if (pairedFile.exists() && pairedFile.length() > 0L) {
            parts.add(
                MultipartUpload.Part.file(
                    "paired",
                    PairedRecordSchema.FILENAME,
                    "application/x-ndjson",
                    pairedFile,
                    pairedFile.length(),
                )
            )
        }
        val classicFile = File(files.dir, ClassicStreamRecord.FILENAME)
        if (classicFile.exists() && classicFile.length() > 0L) {
            parts.add(
                MultipartUpload.Part.file(
                    "classic",
                    ClassicStreamRecord.FILENAME,
                    "application/x-ndjson",
                    classicFile,
                    classicFile.length(),
                )
            )
        }
        if (audioFile != null) {
            parts.add(
                MultipartUpload.Part.file(
                    "audio",
                    files.audio.name,
                    "audio/wav",
                    audioFile,
                    audioFile.length(),
                )
            )
        } else {
            parts.add(MultipartUpload.Part.bytes("audio", "${files.sessionId}.wav", "audio/wav", emptyWav!!))
        }
        photos.forEach { photo ->
            parts.add(
                MultipartUpload.Part.file(
                    PhotoNames.uploadFieldName(photo.name),
                    photo.name,
                    "image/jpeg",
                    photo,
                    photo.length(),
                )
            )
        }
        val response = MultipartUpload.post(files.sessionId, parts)
        File(files.dir, "upload-response.json").writeText(response)
        return true
    }

    companion object {
        const val HOST = "10.8.0.1"
        const val UPLOAD_URL = "http://10.8.0.1:8080/ble-df-collector/upload"
    }
}