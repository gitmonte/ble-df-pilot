package com.bledf.app.crash

import java.io.File

object CrashFiles {
    private val SESSION_ID_PART = Regex("[^A-Za-z0-9._\\-]")

    fun listPending(dir: File, max: Int = 10): List<File> {
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f ->
            f.isFile &&
                f.name.startsWith("crash-") &&
                f.name.endsWith(".txt") &&
                !f.name.endsWith(".sent") &&
                !f.name.contains(".tmp")
        }
            ?.sortedByDescending { it.lastModified() }
            ?.take(max)
            ?: emptyList()
    }

    fun markSent(file: File) {
        val marker = File(file.parentFile, "${file.name}.sent")
        file.renameTo(marker)
    }

    fun sessionIdFor(file: File): String {
        val base = file.name.removeSuffix(".txt")
        val sanitized = base.replace(SESSION_ID_PART, "-")
        val prefix = "crash-"
        val maxBody = 128 - prefix.length
        val body = if (sanitized.length > maxBody) sanitized.take(maxBody) else sanitized
        return prefix + body
    }

    fun buildMetadata(sessionId: String, appVersion: String): String {
        return "{\"session_id\":${jsonString(sessionId)},\"type\":\"crash\",\"app_version\":${jsonString(appVersion)},\"source\":\"native\"}"
    }

    fun buildRecordsLine(filename: String, text: String): String {
        val payload = "{\"filename\":${jsonString(filename)},\"text\":${jsonString(text)}}"
        return "{\"type\":\"crash\",\"source\":\"native\",\"payload\":$payload}\n"
    }

    private fun jsonString(value: String): String {
        val sb = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c.code < 0x20) {
                    sb.append(String.format("\\u%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }
}