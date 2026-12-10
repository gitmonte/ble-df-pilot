package com.bledf.app.ble

/**
 * Coalesce BLE adverts by address and cap page pushes (~10 records/s).
 * Targets are prioritized; among equals, oldest pending slot is emitted first (fair drain).
 */
class BlePagePushCoalescer<T>(
    private val maxRecordsPerWindow: Int = 10,
    private val windowMs: Long = 1_000L,
) {
    private data class Slot<T>(val record: T, val isTarget: Boolean, val updatedMs: Long)

    private val slots = LinkedHashMap<String, Slot<T>>()
    private var windowStartMs = -1L
    private var emittedThisWindow = 0

    fun offer(address: String, isTarget: Boolean, nowMs: Long, record: T) {
        slots[address] = Slot(record, isTarget, nowMs)
    }

    fun pendingCount(): Int = slots.size

    fun poll(nowMs: Long): List<T> {
        rollWindow(nowMs)
        var budget = maxRecordsPerWindow - emittedThisWindow
        if (budget <= 0 || slots.isEmpty()) return emptyList()
        val ordered = slots.entries.sortedWith(
            compareByDescending<Map.Entry<String, Slot<T>>> { it.value.isTarget }
                .thenBy { it.value.updatedMs },
        )
        val out = ArrayList<T>(minOf(budget, ordered.size))
        val remove = ArrayList<String>()
        for (entry in ordered) {
            if (budget <= 0) break
            out.add(entry.value.record)
            remove.add(entry.key)
            budget--
            emittedThisWindow++
        }
        remove.forEach { slots.remove(it) }
        return out
    }

    private fun rollWindow(nowMs: Long) {
        if (windowStartMs < 0L) {
            windowStartMs = nowMs
            emittedThisWindow = 0
            return
        }
        if (nowMs - windowStartMs >= windowMs) {
            windowStartMs = nowMs
            emittedThisWindow = 0
        }
    }
}