package com.bledf.app.ble

import com.bledf.app.log.SessionLogger
import org.json.JSONArray
import org.json.JSONObject

interface TrainingLogSink {
    fun write(line: PairedTrainingLine)
}

fun SessionLogger.asTrainingSink(): TrainingLogSink {
    val logger = this
    return object : TrainingLogSink {
        override fun write(line: PairedTrainingLine) {
            logger.writePairedLine(PairedRecordCodec.toJsonLine(line))
            logger.write(
                line.type,
                mapToJSONObject(line.payload),
                mapToJSONObject(line.recordExtra()),
            )
        }
    }
}

fun jsonObjectToMap(obj: JSONObject): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        out[k] = jsonValueToKotlin(obj.get(k))
    }
    return out
}

private fun jsonValueToKotlin(v: Any?): Any? {
    if (v == null || v == JSONObject.NULL) return null
    if (v is JSONObject) return jsonObjectToMap(v)
    if (v is JSONArray) {
        val list = ArrayList<Any?>()
        for (i in 0 until v.length()) {
            list.add(jsonValueToKotlin(v.get(i)))
        }
        return list
    }
    return v
}

fun mapToJSONObject(map: Map<String, Any?>): JSONObject {
    val o = JSONObject()
    for ((k, v) in map) {
        o.put(k, kotlinToJsonValue(v))
    }
    return o
}

private fun kotlinToJsonValue(v: Any?): Any {
    if (v == null) return JSONObject.NULL
    if (v is Map<*, *>) {
        val nested = JSONObject()
        @Suppress("UNCHECKED_CAST")
        for ((k, val_) in v as Map<String, Any?>) {
            nested.put(k, kotlinToJsonValue(val_))
        }
        return nested
    }
    if (v is List<*>) {
        val arr = JSONArray()
        v.forEach { arr.put(kotlinToJsonValue(it)) }
        return arr
    }
    return v
}