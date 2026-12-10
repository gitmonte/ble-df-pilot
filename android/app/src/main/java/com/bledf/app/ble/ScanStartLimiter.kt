package com.bledf.app.ble

import java.util.ArrayDeque

/**
 * Android allows at most 5 unfiltered startScan calls in 30 seconds
 * (SCAN_FAILED_SCANNING_TOO_FREQUENTLY, error 6). Stay at 4 with backoff.
 */
class ScanStartLimiter(
    private val maxStarts: Int = 4,
    private val windowMs: Long = 30_000L,
    private val nowMs: () -> Long
) {
    private val starts = ArrayDeque<Long>()
    private var backoffUntilMs = 0L
    private var backoffMs = 0L

    @Synchronized
    fun canStart(): Boolean = waitMs() <= 0L

    @Synchronized
    fun waitMs(): Long {
        prune()
        val now = nowMs()
        if (now < backoffUntilMs) return backoffUntilMs - now
        if (starts.size < maxStarts) return 0L
        val oldest = starts.firstOrNull() ?: return 0L
        return (oldest + windowMs - now).coerceAtLeast(0L)
    }

    @Synchronized
    fun recordStart() {
        prune()
        starts.addLast(nowMs())
    }

    @Synchronized
    fun onTooFrequent() {
        backoffMs = if (backoffMs <= 0L) 15_000L else (backoffMs * 2).coerceAtMost(60_000L)
        backoffUntilMs = nowMs() + backoffMs
    }

    @Synchronized
    fun onScanHealthy() {
        backoffMs = 0L
        backoffUntilMs = 0L
    }

    @Synchronized
    fun startsInWindow(): Int {
        prune()
        return starts.size
    }

    private fun prune() {
        val cutoff = nowMs() - windowMs
        while (starts.isNotEmpty() && starts.first() < cutoff) {
            starts.removeFirst()
        }
    }
}