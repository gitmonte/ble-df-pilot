package com.bledf.app.ble

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class LeAdsSplitRates(
    val duringDiscovery: Double,
    val notDuringDiscovery: Double,
)

data class LeAdsSplitTotals(
    val duringDiscovery: Int,
    val notDuringDiscovery: Int,
)

/**
 * Rolling window counter for LE advertisements split by whether classic inquiry is active.
 */
class LeAdsSplitCounter(private val windowMs: Long = 1_000L) {
    private val during = AtomicInteger(0)
    private val notDuring = AtomicInteger(0)
    private val lastRollMs = AtomicLong(0L)
    private val rates = AtomicReference(LeAdsSplitRates(0.0, 0.0))

    fun noteAd(duringClassicDiscovery: Boolean) {
        if (duringClassicDiscovery) during.incrementAndGet() else notDuring.incrementAndGet()
        rollIfNeeded(System.currentTimeMillis())
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): LeAdsSplitRates {
        rollIfNeeded(nowMs)
        return rates.get()
    }

    fun cycleTotalsAndReset(): LeAdsSplitTotals {
        val d = during.getAndSet(0)
        val n = notDuring.getAndSet(0)
        lastRollMs.set(System.currentTimeMillis())
        rates.set(LeAdsSplitRates(0.0, 0.0))
        return LeAdsSplitTotals(d, n)
    }

    fun peekTotals(): LeAdsSplitTotals = LeAdsSplitTotals(during.get(), notDuring.get())

    private fun rollIfNeeded(nowMs: Long) {
        val last = lastRollMs.get()
        if (last == 0L) {
            if (lastRollMs.compareAndSet(0L, nowMs)) return
        }
        val dt = nowMs - lastRollMs.get()
        if (dt < windowMs) return
        if (!lastRollMs.compareAndSet(last, nowMs)) return
        val seconds = dt / 1000.0
        rates.set(
            LeAdsSplitRates(
                duringDiscovery = during.getAndSet(0) / seconds,
                notDuringDiscovery = notDuring.getAndSet(0) / seconds,
            ),
        )
    }
}