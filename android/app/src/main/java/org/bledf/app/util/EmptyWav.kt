package org.bledf.app.util

object EmptyWav {
    fun sixteenKhzMono(): ByteArray = WavPcm.header(0)
}
