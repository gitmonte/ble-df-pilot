package com.bledf.app.upload

import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

internal object MultipartUpload {
    private const val BOUNDARY = "------------BledfNative7a3c9e"

    data class Part(
        val name: String,
        val filename: String?,
        val contentType: String,
        val file: File?,
        val bytes: ByteArray?,
        val length: Long,
    ) {
        companion object {
            fun file(name: String, filename: String, contentType: String, file: File, length: Long) =
                Part(name, filename, contentType, file, null, length.coerceAtLeast(0L))

            fun bytes(name: String, filename: String?, contentType: String, data: ByteArray) =
                Part(name, filename, contentType, null, data, data.size.toLong())
        }
    }

    fun post(sessionId: String, parts: List<Part>): String {
        val host = InetAddress.getByName(SessionUploader.HOST)
        val ip = host.hostAddress
        if (ip != SessionUploader.HOST && host.hostName != SessionUploader.HOST) {
            throw IllegalStateException("refusing upload host $ip")
        }
        val bodyLen = measure(parts)
        val url = URL(SessionUploader.UPLOAD_URL)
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
            if (!UploadedSessionCleanup.isServerConfirmation(text, sessionId)) {
                throw IllegalStateException("server did not confirm $sessionId")
            }
            return text
        } finally {
            conn.disconnect()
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
}