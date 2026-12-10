package com.bledf.app.ble

import java.util.concurrent.ConcurrentHashMap

class AdvertIntervalTracker {
    private val lastMonoNsByAddress = ConcurrentHashMap<String, Long>()

    /**
     * @return interval since previous advert from this address, or null if first sighting.
     */
    fun intervalMsFor(address: String, monoNs: Long): Long? {
        val key = address.lowercase()
        val prev = lastMonoNsByAddress.put(key, monoNs)
        if (prev == null || prev <= 0L) return null
        val deltaNs = monoNs - prev
        if (deltaNs < 0L) return null
        return deltaNs / 1_000_000L
    }

    fun clear() {
        lastMonoNsByAddress.clear()
    }
}