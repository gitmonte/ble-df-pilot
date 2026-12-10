package com.bledf.app.ble

object ClassicDiscoveryScheduler {
    const val DEFAULT_GAP_MS = 2_000L

    fun delayAfterFinishedMs(gapMs: Long = DEFAULT_GAP_MS): Long =
        maxOf(0L, gapMs)

    fun shouldRunDiscovery(scanActive: Boolean, classicEnabled: Boolean): Boolean =
        scanActive && classicEnabled

    fun nextCycleNumber(previous: Int, discoveryFinished: Boolean): Int =
        if (discoveryFinished) previous + 1 else previous
}