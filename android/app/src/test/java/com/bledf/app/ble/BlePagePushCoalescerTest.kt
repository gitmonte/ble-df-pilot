package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlePagePushCoalescerTest {

    @Test
    fun capsAtTenPerSecondAndCoalescesByAddress() {
        val c = BlePagePushCoalescer<Int>(maxRecordsPerWindow = 10, windowMs = 1000L)
        repeat(50) { i ->
            c.offer("a$i", isTarget = false, nowMs = 0L, record = i)
        }
        c.offer("tgt", isTarget = true, nowMs = 0L, record = 99)
        val first = c.poll(0L)
        assertEquals(10, first.size)
        assertTrue(first.contains(99))
        assertEquals(41, c.pendingCount())
        val second = c.poll(1000L)
        assertEquals(10, second.size)
        val third = c.poll(2000L)
        assertEquals(10, third.size)
    }

    @Test
    fun latestPerAddressWins() {
        val c = BlePagePushCoalescer<String>()
        c.offer("x", false, 0L, "old")
        c.offer("x", false, 1L, "new")
        val out = c.poll(1L)
        assertEquals(listOf("new"), out)
    }

    @Test
    fun fortyAddressesDrainWithoutStarvingOldest() {
        val c = BlePagePushCoalescer<Int>(maxRecordsPerWindow = 10, windowMs = 1_000L)
        for (i in 0 until 40) {
            c.offer("addr$i", isTarget = false, nowMs = i.toLong(), record = i)
        }
        val seen = HashSet<Int>()
        var t = 0L
        repeat(5) {
            c.poll(t).forEach { seen.add(it) }
            t += 1_000L
        }
        assertEquals(40, seen.size)
    }
}