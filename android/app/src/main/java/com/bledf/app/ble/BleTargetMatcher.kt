package com.bledf.app.ble

import java.util.Locale
import java.util.regex.Pattern

object BleTargetMatcher {
    private val MAC_TOKEN = Pattern.compile("([0-9a-f]{2}:){5}[0-9a-f]{2}")

    fun isTarget(tokens: Set<String>, address: String, name: String?): Boolean {
        if (tokens.isEmpty()) return false
        val addr = address.lowercase(Locale.US)
        val n = name?.lowercase(Locale.US)
        return tokens.any { token ->
            token == addr || (n != null && (n == token || n.contains(token)))
        }
    }

    fun pickedAddress(tokens: Set<String>): String? {
        return tokens.firstOrNull { MAC_TOKEN.matcher(it).matches() }?.uppercase(Locale.US)
    }
}