package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GattTargetResolverTest {

    @Test
    fun pickedAddressWins() {
        val r = GattTargetResolver.resolve(
            pickedAddress = "AA:BB:CC:DD:EE:FF",
            targetNameTokens = setOf("mywatch"),
            bonded = listOf(BondedDevice("11:22:33:44:55:66", "mywatch")),
            lastAdvert = LastTargetAdvert("99:88:77:66:55:44", "mywatch", true),
        )
        assertEquals("AA:BB:CC:DD:EE:FF", r.address)
        assertEquals(GattTargetSource.PICKED_ADDRESS, r.source)
    }

    @Test
    fun bondedNameBeforeAdvert() {
        val r = GattTargetResolver.resolve(
            pickedAddress = null,
            targetNameTokens = setOf("buds"),
            bonded = listOf(BondedDevice("11:22:33:44:55:66", "My Buds")),
            lastAdvert = LastTargetAdvert("99:88:77:66:55:44", "buds", true),
        )
        assertEquals("11:22:33:44:55:66", r.address)
        assertEquals(GattTargetSource.BONDED_NAME, r.source)
    }

    @Test
    fun lastAdvertWhenNoBondMatch() {
        val r = GattTargetResolver.resolve(
            pickedAddress = null,
            targetNameTokens = setOf("tag"),
            bonded = emptyList(),
            lastAdvert = LastTargetAdvert("99:88:77:66:55:44", "tag", true),
        )
        assertEquals("99:88:77:66:55:44", r.address)
        assertEquals(GattTargetSource.LAST_ADVERT, r.source)
    }

    @Test
    fun noneSelectedReason() {
        val r = GattTargetResolver.resolve(null, emptySet(), emptyList(), null)
        assertNull(r.address)
        assertEquals(GattFailureReason.NO_TARGET_SELECTED, r.reason)
    }
}