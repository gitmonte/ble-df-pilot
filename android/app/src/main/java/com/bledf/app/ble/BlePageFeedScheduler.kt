package com.bledf.app.ble

/**
 * Page BLE push scheduling: every target advert per batch window; non-target latest per address,
 * max ~2/s per address and ~40/s total non-target.
 */
class BlePageFeedScheduler<T>(
    private val nonTargetMinIntervalMs: Long = 500L,
    private val maxNonTargetPerBatch: Int = 4,
) {
    private data class NonTargetSlot<T>(
        val record: T,
        val firstPendingMs: Long,
        val lastUpdateMs: Long,
    )

    private val targetQueue = ArrayDeque<T>()
    private val nonTargets = LinkedHashMap<String, NonTargetSlot<T>>()
    private val nonTargetLastEmittedMs = HashMap<String, Long>()

    fun offer(address: String, isTarget: Boolean, nowMs: Long, record: T) {
        if (isTarget) {
            targetQueue.addLast(record)
            return
        }
        val cur = nonTargets[address]
        nonTargets[address] = if (cur == null) {
            NonTargetSlot(record, nowMs, nowMs)
        } else {
            NonTargetSlot(record, cur.firstPendingMs, nowMs)
        }
    }

    fun pendingCount(): Int = targetQueue.size + nonTargets.size

    fun poll(nowMs: Long): List<T> {
        val out = ArrayList<T>()
        while (targetQueue.isNotEmpty()) {
            out.add(targetQueue.removeFirst())
        }
        if (nonTargets.isEmpty() || maxNonTargetPerBatch <= 0) return out
        val eligible = nonTargets.entries
            .filter { (addr, _) ->
                val last = nonTargetLastEmittedMs[addr] ?: 0L
                last == 0L || nowMs - last >= nonTargetMinIntervalMs
            }
            .sortedBy { (_, slot) -> slot.firstPendingMs }
        var budget = maxNonTargetPerBatch
        val remove = ArrayList<String>()
        for (entry in eligible) {
            if (budget <= 0) break
            out.add(entry.value.record)
            nonTargetLastEmittedMs[entry.key] = nowMs
            remove.add(entry.key)
            budget--
        }
        remove.forEach { nonTargets.remove(it) }
        return out
    }
}