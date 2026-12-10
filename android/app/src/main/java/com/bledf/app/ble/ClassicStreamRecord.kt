package com.bledf.app.ble

object ClassicStreamRecord {
    const val FILENAME = "classic.jsonl"
    const val RECORD_TYPE = "bt_classic"

    fun serializeFound(
        wallMs: Long,
        elapsedNs: Long,
        snapshot: ClassicFoundSnapshot,
        discoveryCycle: Int,
        sessionId: String?,
    ): String {
        return buildString {
            append('{')
            append("\"record_type\":").append(PairedRecordCodec.jsonString(RECORD_TYPE)).append(',')
            append("\"event\":").append(PairedRecordCodec.jsonString("found")).append(',')
            append("\"t_ms\":").append(wallMs).append(',')
            append("\"ts_wall_ms\":").append(wallMs).append(',')
            append("\"elapsed_realtime_ns\":").append(elapsedNs).append(',')
            append("\"address\":").append(PairedRecordCodec.jsonString(snapshot.address)).append(',')
            append("\"name\":").append(PairedRecordCodec.jsonValue(snapshot.name)).append(',')
            append("\"rssi\":").append(PairedRecordCodec.jsonValue(snapshot.rssi)).append(',')
            append("\"major_class\":").append(PairedRecordCodec.jsonValue(snapshot.majorClass)).append(',')
            append("\"device_class\":").append(PairedRecordCodec.jsonValue(snapshot.deviceClass)).append(',')
            append("\"device_type\":").append(snapshot.deviceType).append(',')
            append("\"bond_state\":").append(snapshot.bondState).append(',')
            append("\"discovery_cycle\":").append(discoveryCycle)
            if (sessionId != null) {
                append(',').append("\"session_id\":").append(PairedRecordCodec.jsonString(sessionId))
            }
            append('}')
        }
    }

    fun serializeCycleSummary(
        wallMs: Long,
        elapsedNs: Long,
        discoveryCycle: Int,
        durationMs: Long,
        leDuring: Double,
        leNotDuring: Double,
        leDuringCount: Int,
        leNotDuringCount: Int,
        sessionId: String?,
    ): String {
        return buildString {
            append('{')
            append("\"record_type\":").append(PairedRecordCodec.jsonString(RECORD_TYPE)).append(',')
            append("\"event\":").append(PairedRecordCodec.jsonString("cycle_summary")).append(',')
            append("\"t_ms\":").append(wallMs).append(',')
            append("\"ts_wall_ms\":").append(wallMs).append(',')
            append("\"elapsed_realtime_ns\":").append(elapsedNs).append(',')
            append("\"discovery_cycle\":").append(discoveryCycle).append(',')
            append("\"duration_ms\":").append(durationMs).append(',')
            append("\"le_ads_per_sec_during\":").append(leDuring).append(',')
            append("\"le_ads_per_sec_not_during\":").append(leNotDuring).append(',')
            append("\"le_ad_count_during\":").append(leDuringCount).append(',')
            append("\"le_ad_count_not_during\":").append(leNotDuringCount)
            if (sessionId != null) {
                append(',').append("\"session_id\":").append(PairedRecordCodec.jsonString(sessionId))
            }
            append('}')
        }
    }

    fun serializeDiscoveryEvent(
        wallMs: Long,
        elapsedNs: Long,
        event: String,
        discoveryCycle: Int,
        sessionId: String?,
        detail: String? = null,
    ): String {
        return buildString {
            append('{')
            append("\"record_type\":").append(PairedRecordCodec.jsonString(RECORD_TYPE)).append(',')
            append("\"event\":").append(PairedRecordCodec.jsonString(event)).append(',')
            append("\"t_ms\":").append(wallMs).append(',')
            append("\"ts_wall_ms\":").append(wallMs).append(',')
            append("\"elapsed_realtime_ns\":").append(elapsedNs).append(',')
            append("\"discovery_cycle\":").append(discoveryCycle)
            if (detail != null) {
                append(',').append("\"detail\":").append(PairedRecordCodec.jsonString(detail))
            }
            if (sessionId != null) {
                append(',').append("\"session_id\":").append(PairedRecordCodec.jsonString(sessionId))
            }
            append('}')
        }
    }
}