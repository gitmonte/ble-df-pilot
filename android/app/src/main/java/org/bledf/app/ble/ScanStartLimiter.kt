package org.bledf.app.ble

import java.util.ArrayDeque

/**
 * Android reports SCAN_FAILED_SCANNING_TOO_FREQUENTLY (error 6) when an app
 * starts scans too often. The usual description is at most 5 unfiltered
 * startScan calls in 30 seconds; this limiter stays at 4 with backoff.
 * See ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY.
 */
class ScanStartLimiter(
    private val maxStarts: Int = 4,
    private val windowMs: Long = 30_000L,
    private val nowMs: () -> Long
) {
    private val starts = ArrayDeque<Long>()
    private var backoffUntilMs = 0L
    private var backoffMs = 0L

    fun canStart(): Boolean = waitMs() <= 0L

    fun waitMs(): Long {
        prune()
        val now = nowMs()
        if (now < backoffUntilMs) return backoffUntilMs - now
        if (starts.size < maxStarts) return 0L
        val oldest = starts.firstOrNull() ?: return 0L
        return (oldest + windowMs - now).coerceAtLeast(0L)
    }

    fun recordStart() {
        prune()
        starts.addLast(nowMs())
    }

    fun onTooFrequent() {
        backoffMs = if (backoffMs <= 0L) 15_000L else (backoffMs * 2).coerceAtMost(60_000L)
        backoffUntilMs = nowMs() + backoffMs
    }

    fun onScanHealthy() {
        backoffMs = 0L
        backoffUntilMs = 0L
    }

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
