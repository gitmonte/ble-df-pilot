package org.bledf.app

import org.bledf.app.util.PhotoNames
import org.bledf.app.util.WavPcm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import java.io.RandomAccessFile

class WavPcmTest {
    @Test
    fun headerHasClassicPcmFields() {
        val header = WavPcm.header(32000)
        assertEquals(44, header.size)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val riff = ByteArray(4)
        buf.get(riff)
        assertEquals("RIFF", String(riff))
        assertEquals(36 + 32000, buf.int)
        val wave = ByteArray(4)
        buf.get(wave)
        assertEquals("WAVE", String(wave))
        buf.position(22)
        assertEquals(1, buf.short.toInt())
        assertEquals(16000, buf.int)
        buf.position(40)
        assertEquals(32000, buf.int)
    }

    @Test
    fun emptyHeaderIsValid() {
        val header = WavPcm.header(0)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(4)
        assertEquals(36, buf.int)
        buf.position(40)
        assertEquals(0, buf.int)
    }

    @Test
    fun durationMatchesByteRate() {
        assertEquals(0L, WavPcm.durationMs(0))
        assertEquals(1000L, WavPcm.durationMs(WavPcm.BYTES_PER_SECOND.toLong()))
        assertEquals(2000L, WavPcm.durationMs(WavPcm.BYTES_PER_SECOND.toLong() * 2))
    }

    @Test
    fun photoNamesAreSafe() {
        val name = PhotoNames.newJpegName()
        assertTrue(name, PhotoNames.isSafeJpegName(name))
        assertEquals("photo__$name", PhotoNames.uploadFieldName(name))
        assertFalse(PhotoNames.isSafeJpegName("../x.jpg"))
        assertFalse(PhotoNames.isSafeJpegName("photo-1.png"))
        assertFalse(PhotoNames.isSafeJpegName("photo-1.jpg.exe"))
    }

    @Test
    fun repairsZeroLengthHeaderWhenDataFollows() {
        val wav = File.createTempFile("bledf", ".wav")
        try {
            RandomAccessFile(wav, "rw").use { raf ->
                WavPcm.writeHeader(raf, 0)
                raf.seek(WavPcm.HEADER_SIZE.toLong())
                raf.write(ByteArray(16000))
            }
            assertTrue(WavPcm.repairHeaderIfNeeded(wav))
            assertFalse(WavPcm.repairHeaderIfNeeded(wav))
            RandomAccessFile(wav, "r").use { raf ->
                raf.seek(40)
                val buf = ByteArray(4)
                raf.readFully(buf)
                assertEquals(16000, ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int)
            }
        } finally {
            wav.delete()
        }
    }
}
