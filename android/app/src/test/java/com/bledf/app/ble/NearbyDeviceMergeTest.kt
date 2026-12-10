package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyDeviceMergeTest {
    private val addrA = "AA:BB:CC:DD:EE:FF"
    private val addrB = "11:22:33:44:55:66"

    @Test
    fun merge_nameFromClassicFillsNamelessLe() {
        val le = NearbyDeviceRow(addrA, null, -80, hasLe = true, hasClassic = false, null, 1000L)
        val classic = NearbyDeviceRow(addrA, "TOZO HT3", -65, hasLe = false, hasClassic = true, "Audio/Video", 1000L)
        val merged = NearbyDeviceMerge.merge(listOf(le), listOf(classic), nowMs = 1000L)
        assertEquals(1, merged.size)
        assertEquals("TOZO HT3", merged[0].name)
        assertTrue(merged[0].hasLe)
        assertTrue(merged[0].hasClassic)
    }

    @Test
    fun merge_bothBadgesSameAddress() {
        val combined = NearbyDeviceMerge.combine(
            NearbyDeviceRow(addrA, "LE only", -70, true, false, null, 1000L),
            NearbyDeviceRow(addrA, "Classic name", -60, false, true, "Phone", 1000L),
        )
        assertTrue(combined.hasLe)
        assertTrue(combined.hasClassic)
        assertEquals("Classic name", combined.name)
    }

    @Test
    fun merge_orderingByRssi() {
        val le = NearbyDeviceRow(addrB, "B", -90, true, false, null, 1000L)
        val classic = NearbyDeviceRow(addrA, "A", -50, false, true, null, 1000L)
        val merged = NearbyDeviceMerge.merge(listOf(le), listOf(classic), nowMs = 1000L)
        assertEquals(addrA, merged[0].address)
        assertEquals(addrB, merged[1].address)
    }

    @Test
    fun merge_dropsStaleRows() {
        val stale = NearbyDeviceRow(addrA, "old", -60, true, false, null, 0L)
        val merged = NearbyDeviceMerge.merge(listOf(stale), emptyList(), nowMs = 35_000L)
        assertTrue(merged.isEmpty())
    }

    @Test
    fun isStale_respectsWindow() {
        assertFalse(NearbyDeviceMerge.isStale(29_999L, 0L))
        assertTrue(NearbyDeviceMerge.isStale(30_000L, 0L))
    }
}