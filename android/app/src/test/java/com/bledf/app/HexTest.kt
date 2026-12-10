package com.bledf.app

import com.bledf.app.util.Hex
import org.junit.Assert.assertEquals
import org.junit.Test

class HexTest {
    @Test
    fun encodesBytes() {
        assertEquals("", Hex.bytesToHex(null))
        assertEquals("", Hex.bytesToHex(byteArrayOf()))
        assertEquals("000fff", Hex.bytesToHex(byteArrayOf(0x00, 0x0f, 0xff.toByte())))
    }
}
