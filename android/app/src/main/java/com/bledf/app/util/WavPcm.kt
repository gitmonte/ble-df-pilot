package com.bledf.app.util

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Classic PCM WAV helper. 16 kHz mono PCM16 is enough for speech and later
 * training, and keeps a long session's file size around 2 MB per minute.
 * The web collector uses 48 kHz; native uses 16 kHz on purpose.
 */
object WavPcm {
    const val SAMPLE_RATE = 16000
    const val CHANNELS = 1
    const val BITS = 16
    const val HEADER_SIZE = 44
    val BYTES_PER_SECOND: Int = SAMPLE_RATE * CHANNELS * (BITS / 8)

    fun header(dataSize: Int): ByteArray {
        val size = if (dataSize < 0) 0 else dataSize
        val buf = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(36 + size)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(CHANNELS.toShort())
        buf.putInt(SAMPLE_RATE)
        buf.putInt(SAMPLE_RATE * CHANNELS * (BITS / 8))
        buf.putShort((CHANNELS * (BITS / 8)).toShort())
        buf.putShort(BITS.toShort())
        buf.put("data".toByteArray())
        buf.putInt(size)
        return buf.array()
    }

    fun writeHeader(raf: RandomAccessFile, dataSize: Int) {
        raf.seek(0)
        raf.write(header(dataSize))
    }

    fun repairHeaderIfNeeded(file: java.io.File): Boolean {
        if (!file.isFile || file.length() < HEADER_SIZE) return false
        val dataSize = (file.length() - HEADER_SIZE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(0)
        java.io.RandomAccessFile(file, "rw").use { raf ->
            raf.seek(40)
            val buf = ByteArray(4)
            val n = raf.read(buf)
            val declared = if (n == 4) {
                java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            } else -1
            if (declared == dataSize) return false
            writeHeader(raf, dataSize)
        }
        return true
    }

    fun durationMs(dataBytes: Long): Long {
        if (dataBytes <= 0L) return 0L
        return dataBytes * 1000L / BYTES_PER_SECOND
    }
}
