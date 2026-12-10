package com.bledf.app.util

import android.os.Handler

class MainStallWatchdog(
    private val handler: Handler,
    private val onStallMs: (Long) -> Unit,
    private val intervalMs: Long = 1_000L,
    private val stallThresholdMs: Long = 1_500L,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private var lastTickMs = 0L
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = nowMs()
            if (lastTickMs > 0L) {
                val gap = now - lastTickMs
                if (gap > stallThresholdMs) {
                    onStallMs(gap)
                }
            }
            lastTickMs = now
            handler.postDelayed(this, intervalMs)
        }
    }

    fun start() {
        if (running) return
        running = true
        lastTickMs = nowMs()
        handler.postDelayed(tick, intervalMs)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
    }
}