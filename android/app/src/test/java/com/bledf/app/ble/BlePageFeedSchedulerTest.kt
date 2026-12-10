package com.bledf.app.ble

import com.bledf.app.util.FlushPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlePageFeedSchedulerTest {

    @Test
    fun targetAdvertsAllDeliveredPerFlush() {
        val s = BlePageFeedScheduler<String>()
        repeat(10) { i ->
            s.offer("t", isTarget = true, nowMs = 0, record = "t$i")
        }
        val batch = s.poll(100L)
        assertEquals(10, batch.size)
    }

    @Test
    fun targetTenPerSecondDeliveredOverOneSecond() {
        val s = BlePageFeedScheduler<String>()
        repeat(10) { i -> s.offer("target", true, i * 100L, "t$i") }
        var delivered = 0
        repeat(10) { i -> delivered += s.poll((i + 1) * 100L).size }
        assertEquals(10, delivered)
    }

    @Test
    fun nonTargetRateLimitedPerAddress() {
        val s = BlePageFeedScheduler<String>(nonTargetMinIntervalMs = 500L, maxNonTargetPerBatch = 4)
        s.offer("a", false, 0, "a1")
        val first = s.poll(100L).size
        s.offer("a", false, 200, "a2")
        val second = s.poll(400L).size
        assertEquals(1, first)
        assertEquals(0, second)
        val third = s.poll(600L).size
        assertEquals(1, third)
    }
}