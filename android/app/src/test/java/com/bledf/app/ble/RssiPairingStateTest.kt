package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RssiPairingStateTest {

  @Test
  fun gattPairsNearestPrecedingAdvert() {
    val p = RssiPairingState()
    p.noteAdvert(1, 1_000_000_000L, -70, -4, "aa01")
    p.noteAdvert(2, 2_000_000_000L, -65, -4, "aa02")
    val pair = p.pairForGatt(2_500_000_000L)
    assertEquals(2L, pair.advSeq)
    assertEquals(500L, pair.advAgeMs)
    assertEquals(-65, pair.advRssi)
    assertEquals("aa02", pair.advRawHex)
  }

  @Test
  fun advertPairsLatestGattWhenConnected() {
    val p = RssiPairingState()
    p.noteGatt(10, 5_000_000_000L, -60)
    val pair = p.pairForAdvert(5_200_000_000L, gattConnected = true)
    assertEquals(10L, pair.gattSeq)
    assertEquals(200L, pair.gattAgeMs)
    assertEquals(-60, pair.gattRssi)
  }

  @Test
  fun advertSkipsGattWhenNotConnected() {
    val p = RssiPairingState()
    p.noteGatt(10, 5_000_000_000L, -60)
    val pair = p.pairForAdvert(5_200_000_000L, gattConnected = false)
    assertNull(pair.gattSeq)
  }
}