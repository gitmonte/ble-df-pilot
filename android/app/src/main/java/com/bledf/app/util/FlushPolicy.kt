package com.bledf.app.util

/**
 * Timing and sizing for batched WebView pushes. Pure logic — no Android APIs.
 */
object FlushPolicy {
    const val FLUSH_INTERVAL_MS = 250L
    const val PAGE_BLE_FLUSH_MS = 100L
    const val MAX_BLE_BACKLOG = 200

    const val BLE_DRAIN_MAX = 20
    const val SENSOR_DRAIN_MAX = 40
    const val EVENT_DRAIN_MAX = 20

    fun drainMax(kind: String): Int = when (kind) {
        "ble" -> BLE_DRAIN_MAX
        "sensors" -> SENSOR_DRAIN_MAX
        else -> EVENT_DRAIN_MAX
    }

    /** How many oldest BLE page records to drop when [queueSize] exceeds [MAX_BLE_BACKLOG]. */
    fun excessBleToDrop(queueSize: Int): Int =
        (queueSize - MAX_BLE_BACKLOG).coerceAtLeast(0)

    fun shouldScheduleFlush(hasPendingFlush: Boolean): Boolean = !hasPendingFlush

    fun shouldSchedulePageBleFlush(hasPendingPageFlush: Boolean): Boolean =
        shouldScheduleFlush(hasPendingPageFlush)
}