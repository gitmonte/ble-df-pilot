package com.bledf.app.util

import org.json.JSONArray
import org.json.JSONObject

object PageJsBuilder {
    fun build(kind: String, records: List<JSONObject>): String {
        if (records.isEmpty()) return ""
        val arr = JSONArray()
        records.forEach { arr.put(it) }
        val fn = when (kind) {
            "ble" -> "nativeBle"
            "sensors" -> "nativeSensors"
            else -> "nativeEvent"
        }
        return """
            (function(){
              try {
                var recs = $arr;
                var fn = window.$fn;
                for (var i = 0; i < recs.length; i++) {
                  if (typeof fn === "function") fn(recs[i]);
                  window.dispatchEvent(new CustomEvent("$fn", {detail: recs[i]}));
                }
              } catch (e) {}
            })();
        """.trimIndent()
    }
}