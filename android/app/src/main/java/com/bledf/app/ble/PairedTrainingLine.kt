package com.bledf.app.ble

/**
 * One row in [PairedRecordSchema.FILENAME] (pure Kotlin, no Android types).
 */
data class PairedTrainingLine(
    val tWallMs: Long,
    val tMonoNs: Long,
    val seq: Long,
    val rssiMode: String,
    val type: String,
    val payload: Map<String, Any?>,
    val device: TargetDeviceInfo = TargetDeviceInfo.empty(),
) {
    fun recordExtra(): Map<String, Any?> {
        val base = mapOf(
            "t_wall_ms" to tWallMs,
            "t_mono_ns" to tMonoNs,
            "seq" to seq,
            "rssi_mode" to rssiMode,
        )
        return base + device.envelopeFields()
    }
}