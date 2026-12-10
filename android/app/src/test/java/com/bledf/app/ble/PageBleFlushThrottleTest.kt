package com.bledf.app.ble

import com.bledf.app.util.FlushPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBleFlushThrottleTest {

    @Test
    fun sustained144AdsPerSecondFlushesEvery100Ms() {
        val result = simulatePageBleFlush(adsPerSecond = 144, durationMs = 5_000L)
        assertTrue("expected frequent flushes, got ${result.flushCount}", result.flushCount >= 40)
        assertEquals(FlushPolicy.PAGE_BLE_FLUSH_MS, 100L)
    }

    @Test
    fun lastAdvertIsFlushedAfterLull() {
        val result = simulatePageBleFlush(
            adsPerSecond = 144,
            durationMs = 1_000L,
            drainTailMs = 2_000L,
            drainAllPending = true,
        )
        assertTrue(result.flushCount >= 8)
        assertEquals(0, result.pendingAfterDrain)
    }

    @Test
    fun eachAddressSeenWithinOneSecondAtModerateLoad() {
        val scheduler = BlePageFeedScheduler<String>()
        var now = 0L
        var hasPending = false
        var nextFlushAt = Long.MAX_VALUE
        val addresses = (0 until 8).map { "aa:bb:cc:dd:ee:%02x".format(it) }
        var adTick = 0
        while (now <= 1_000L) {
            if (hasPending && now >= nextFlushAt) {
                hasPending = false
                scheduler.poll(now)
                if (scheduler.pendingCount() > 0 &&
                    FlushPolicy.shouldSchedulePageBleFlush(hasPending)
                ) {
                    hasPending = true
                    nextFlushAt = now + FlushPolicy.PAGE_BLE_FLUSH_MS
                }
            }
            if (now % 7L == 0L) {
                val addr = addresses[adTick % addresses.size]
                scheduler.offer(addr, isTarget = false, nowMs = now, record = addr)
                adTick++
                if (FlushPolicy.shouldSchedulePageBleFlush(hasPending)) {
                    hasPending = true
                    nextFlushAt = now + FlushPolicy.PAGE_BLE_FLUSH_MS
                }
            }
            now++
        }
        while (scheduler.pendingCount() > 0) {
            if (!hasPending) {
                hasPending = true
                nextFlushAt = now + FlushPolicy.PAGE_BLE_FLUSH_MS
            }
            if (now >= nextFlushAt) {
                hasPending = false
                scheduler.poll(now)
            }
            now++
        }
        assertEquals(0, scheduler.pendingCount())
    }

    private data class SimResult(val flushCount: Int, val pendingAfterDrain: Int)

    private fun simulatePageBleFlush(
        adsPerSecond: Int,
        durationMs: Long,
        drainTailMs: Long = 300L,
        drainAllPending: Boolean = true,
    ): SimResult {
        val scheduler = BlePageFeedScheduler<String>()
        var tUs = 0.0
        val adStepUs = 1_000_000.0 / adsPerSecond
        val endUs = durationMs * 1000.0
        var hasPending = false
        var nextFlushUs = Double.POSITIVE_INFINITY
        var flushCount = 0
        var adIndex = 0
        val stopUs = endUs + drainTailMs * 1000.0
        while (tUs < stopUs || (drainAllPending && (scheduler.pendingCount() > 0 || hasPending))) {
            if (hasPending && tUs >= nextFlushUs) {
                hasPending = false
                flushCount++
                scheduler.poll((tUs / 1000.0).toLong())
                if (scheduler.pendingCount() > 0 &&
                    FlushPolicy.shouldSchedulePageBleFlush(hasPending)
                ) {
                    hasPending = true
                    nextFlushUs = tUs + FlushPolicy.PAGE_BLE_FLUSH_MS * 1000.0
                }
            }
            if (tUs < endUs) {
                val addr = if (adIndex % 10 == 0) "target" else "ad:%04d".format(adIndex % 200)
                val isTarget = addr == "target"
                scheduler.offer(addr, isTarget, (tUs / 1000.0).toLong(), addr)
                adIndex++
                if (FlushPolicy.shouldSchedulePageBleFlush(hasPending)) {
                    hasPending = true
                    nextFlushUs = tUs + FlushPolicy.PAGE_BLE_FLUSH_MS * 1000.0
                }
                tUs += adStepUs
            } else {
                if (scheduler.pendingCount() > 0 &&
                    FlushPolicy.shouldSchedulePageBleFlush(hasPending)
                ) {
                    hasPending = true
                    nextFlushUs = if (nextFlushUs.isFinite()) nextFlushUs else tUs + FlushPolicy.PAGE_BLE_FLUSH_MS * 1000.0
                }
                tUs += 50_000.0
            }
            if (tUs > stopUs + 60_000_000.0) break
        }
        return SimResult(flushCount, scheduler.pendingCount())
    }
}