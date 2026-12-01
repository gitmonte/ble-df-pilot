package org.bledf.app.util

object Hex {
    private val DIGITS = "0123456789abcdef".toCharArray()

    fun bytesToHex(bytes: ByteArray?): String {
        if (bytes == null || bytes.isEmpty()) return ""
        val out = CharArray(bytes.size * 2)
        var i = 0
        for (b in bytes) {
            val v = b.toInt() and 0xff
            out[i++] = DIGITS[v ushr 4]
            out[i++] = DIGITS[v and 0x0f]
        }
        return String(out)
    }
}
