package com.bledf.app.util

import java.security.SecureRandom
import java.util.Calendar
import java.util.TimeZone

object SessionIds {
    private val SESSION_RE = Regex("^[A-Za-z0-9._\\-]{1,128}$")
    private val SAFE_RE = Regex("[^A-Za-z0-9._\\-]+")
    private val random = SecureRandom()

    fun isValid(id: String): Boolean = SESSION_RE.matches(id)

    fun sanitize(raw: String): String {
        val cleaned = SAFE_RE.replace(raw.trim(), "-").trim('-')
        if (cleaned.isEmpty()) return newNativeId()
        return cleaned.take(128)
    }

    fun newNativeId(): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        val stamp = String.format(
            "n-%04d%02d%02d-%02d%02d%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            cal.get(Calendar.SECOND)
        )
        return "$stamp-${randomToken(8)}"
    }

    fun nativeLinked(pageSessionId: String): String {
        val base = sanitize(pageSessionId)
        val linked = if (base.endsWith("-native")) base else "$base-native"
        return if (linked.length <= 128) linked else linked.take(128)
    }

    fun randomToken(len: Int): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        val sb = StringBuilder(len)
        repeat(len) { sb.append(alphabet[random.nextInt(alphabet.length)]) }
        return sb.toString()
    }
}
