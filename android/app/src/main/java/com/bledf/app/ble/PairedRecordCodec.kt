package com.bledf.app.ble

/**
 * Pure JSON/CSV serialization for paired training export (no Android / org.json).
 */
object PairedRecordCodec {

    fun toJsonLine(line: PairedTrainingLine): String {
        return buildString {
            append('{')
            append("\"t_wall_ms\":").append(line.tWallMs).append(',')
            append("\"t_mono_ns\":").append(line.tMonoNs).append(',')
            append("\"seq\":").append(line.seq).append(',')
            append("\"rssi_mode\":").append(jsonString(line.rssiMode)).append(',')
            append("\"type\":").append(jsonString(line.type)).append(',')
            append("\"device_name\":").append(jsonValue(line.device.name ?: "")).append(',')
            append("\"device_address\":").append(jsonValue(line.device.address ?: "")).append(',')
            append("\"device_type\":").append(jsonString(line.device.normalizedType())).append(',')
            append("\"device_class_major\":").append(jsonValue(line.device.deviceClassMajor)).append(',')
            append("\"device_class_minor\":").append(jsonValue(line.device.deviceClassMinor)).append(',')
            append("\"device_class\":").append(jsonValue(line.device.deviceClass)).append(',')
            append("\"payload\":").append(jsonValue(line.payload))
            append('}')
        }
    }

    fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun jsonValue(v: Any?): String = when (v) {
        null -> "null"
        is Boolean -> if (v) "true" else "false"
        is Number -> v.toString()
        is String -> jsonString(v)
        is Map<*, *> -> {
            val entries = v.entries.map { (k, val_) ->
                jsonString(k.toString()) + ":" + jsonValue(val_)
            }
            entries.joinToString(",", "{", "}")
        }
        is List<*> -> v.joinToString(",", "[", "]") { jsonValue(it) }
        else -> jsonString(v.toString())
    }
}