package org.bledf.app.upload

import org.bledf.app.AppStatus
import org.bledf.app.BuildConfig
import org.bledf.app.log.SessionLogger
import org.bledf.app.util.EmptyWav
import org.bledf.app.util.PhotoNames
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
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
            // Never delete the session folder. Only record the attempt.
            File(files.dir, "upload-status.txt").writeText(if (ok) "200 $last" else last)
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
        val parts = ArrayList<Part>()
        parts.add(Part.bytes("session_id", null, "text/plain; charset=utf-8", files.sessionId.toByteArray()))
        parts.add(Part.file("metadata", "metadata.json", "application/json", metadataFile, metadataFile.length()))
        val recordsLen = if (recordsFile.exists()) recordsFile.length() else 0L
        parts.add(Part.file("records", "records.jsonl", "application/x-ndjson", recordsFile, recordsLen))
        if (audioFile != null) {
            parts.add(Part.file("audio", files.audio.name, "audio/wav", audioFile, audioFile.length()))
        } else {
            parts.add(Part.bytes("audio", "${files.sessionId}.wav", "audio/wav", emptyWav!!))
        }
        photos.forEach { photo ->
            parts.add(Part.file(PhotoNames.uploadFieldName(photo.name), photo.name, "image/jpeg", photo, photo.length()))
        }
        val bodyLen = measure(parts)
        val url = URL(UPLOAD_URL)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 120000
            doOutput = true
            requestMethod = "POST"
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$BOUNDARY")
            setFixedLengthStreamingMode(bodyLen)
            instanceFollowRedirects = false
        }
        try {
            conn.outputStream.use { out -> writeParts(out, parts) }
            val code = conn.responseCode
            val text = try {
                (if (code >= 400) conn.errorStream else conn.inputStream)
                    ?.readBytes()
                    ?.toString(Charsets.UTF_8)
                    ?: ""
            } catch (_: Exception) {
                ""
            }
            if (code != 200) {
                throw IllegalStateException("HTTP $code $text")
            }
            File(files.dir, "upload-response.json").writeText(text)
            return true
        } finally {
            conn.disconnect()
        }
    }

    private data class Part(
        val name: String,
        val filename: String?,
        val contentType: String,
        val file: File?,
        val bytes: ByteArray?,
        val length: Long
    ) {
        companion object {
            fun file(name: String, filename: String, contentType: String, file: File, length: Long) =
                Part(name, filename, contentType, file, null, length.coerceAtLeast(0L))
            fun bytes(name: String, filename: String?, contentType: String, data: ByteArray) =
                Part(name, filename, contentType, null, data, data.size.toLong())
        }
    }

    private fun headerOf(part: Part): ByteArray {
        val disp = if (part.filename != null) {
            "Content-Disposition: form-data; name=\"${part.name}\"; filename=\"${part.filename}\"\r\n"
        } else {
            "Content-Disposition: form-data; name=\"${part.name}\"\r\n"
        }
        return ("--$BOUNDARY\r\n$disp" + "Content-Type: ${part.contentType}\r\n\r\n").toByteArray()
    }

    private fun measure(parts: List<Part>): Long {
        var n = 0L
        parts.forEach { p ->
            n += headerOf(p).size
            n += p.length
            n += 2
        }
        n += "--$BOUNDARY--\r\n".toByteArray().size
        return n
    }

    private fun writeParts(out: OutputStream, parts: List<Part>) {
        val buf = ByteArray(64 * 1024)
        parts.forEach { p ->
            out.write(headerOf(p))
            if (p.bytes != null) {
                out.write(p.bytes)
            } else if (p.file != null && p.file.exists() && p.length > 0L) {
                FileInputStream(p.file).use { input ->
                    var left = p.length
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        left -= n
                    }
                }
            }
            out.write("\r\n".toByteArray())
        }
        out.write("--$BOUNDARY--\r\n".toByteArray())
        out.flush()
    }

    companion object {
        val UPLOAD_URL: String
            get() {
                val base = BuildConfig.BLE_DF_SERVER_URL
                return if (base.endsWith("/")) base + "upload" else base + "/upload"
            }
        private const val BOUNDARY = "------------BledfNative7a3c9e"
    }
}
