package com.bledf.app.ble

object ScanRestartGate {
    fun shouldRestart(
        nowMs: Long,
        lastRestartMs: Long,
        minGapMs: Long,
        urgent: Boolean,
    ): Boolean {
        if (urgent) return true
        return nowMs - lastRestartMs >= minGapMs
    }
}