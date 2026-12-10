package com.bledf.app.ble

/**
 * CSV-friendly flat columns for [FILENAME] (one row per line in export).
 *
 * Columns: session_id, seq, t_wall_ms, t_mono_ns, rssi_mode, record_type, address,
 * passive_rssi, gatt_rssi, adv_interval_ms, adv_tx_power, adv_raw_hex,
 * adv_seq, adv_age_ms, gatt_seq, gatt_age_ms, adv_rssi
 */
object PairedRecordSchema {
    const val FILENAME = "paired.jsonl"
    const val CSV_HEADER =
        "session_id,seq,t_wall_ms,t_mono_ns,rssi_mode,record_type,address," +
            "passive_rssi,gatt_rssi,adv_interval_ms,adv_tx_power,adv_raw_hex," +
            "adv_seq,adv_age_ms,gatt_seq,gatt_age_ms,adv_rssi," +
            "device_name,device_address,device_type,device_class"

    fun toCsvRow(sessionId: String?, line: PairedTrainingLine): String {
        val p = line.payload
        val address = p["address"]?.toString() ?: ""
        val passiveRssi = if (line.type == "advert") numOrEmpty(p["rssi"]) else ""
        val gattRssiVal = when (line.type) {
            "gatt_rssi" -> numOrEmpty(p["rssi"])
            "advert" -> numOrEmpty(p["gatt_rssi"])
            else -> ""
        }
        val advRssiCol = if (line.type == "gatt_rssi") numOrEmpty(p["adv_rssi"]) else ""
        val interval = if (line.type == "advert") numOrEmpty(p["interval_ms"]) else ""
        val advTx = when (line.type) {
            "advert" -> numOrEmpty(p["tx_power"])
            "gatt_rssi" -> numOrEmpty(p["adv_tx_power"])
            else -> ""
        }
        val rawHex = when (line.type) {
            "advert" -> csvField(p["raw_hex"]?.toString())
            "gatt_rssi" -> csvField(p["adv_raw_hex"]?.toString())
            else -> ""
        }
        val advSeq = when (line.type) {
            "gatt_rssi" -> numOrEmpty(p["adv_seq"])
            else -> ""
        }
        val advAge = when (line.type) {
            "gatt_rssi" -> numOrEmpty(p["adv_age_ms"])
            else -> ""
        }
        val gattSeq = when (line.type) {
            "advert" -> numOrEmpty(p["gatt_seq"])
            else -> ""
        }
        val gattAge = when (line.type) {
            "advert" -> numOrEmpty(p["gatt_age_ms"])
            else -> ""
        }
        return listOf(
            csvField(sessionId ?: ""),
            line.seq.toString(),
            line.tWallMs.toString(),
            line.tMonoNs.toString(),
            csvField(line.rssiMode),
            csvField(line.type),
            csvField(address),
            passiveRssi,
            gattRssiVal,
            interval,
            advTx,
            rawHex,
            advSeq,
            advAge,
            gattSeq,
            gattAge,
            advRssiCol,
            csvField(line.device.name ?: ""),
            csvField(line.device.address ?: ""),
            csvField(line.device.normalizedType()),
            numOrEmpty(line.device.deviceClass),
        ).joinToString(",")
    }

    private fun csvField(s: String?): String {
        if (s == null) return ""
        val needsQuote = s.contains(',') || s.contains('"') || s.contains('\n')
        if (!needsQuote) return s
        return "\"" + s.replace("\"", "\"\"") + "\""
    }

    private fun numOrEmpty(v: Any?): String {
        if (v == null) return ""
        return v.toString()
    }
}