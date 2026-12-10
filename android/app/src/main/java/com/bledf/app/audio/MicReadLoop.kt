package com.bledf.app.audio

/**
 * Pure decisions for [AudioRecord.read] results (unit-testable).
 */
object MicReadLoop {
    sealed class Step {
        data object Continue : Step()
        data class SleepMs(val ms: Long) : Step()
        data class Stop(val errorCode: Int) : Step()
    }

    fun afterRead(bytesRead: Int, zeroReadCount: Int): Step {
        if (bytesRead > 0) return Step.Continue
        if (bytesRead == 0) {
            val sleep = minOf(20L, 2L + zeroReadCount.coerceAtMost(9))
            return Step.SleepMs(sleep)
        }
        return Step.Stop(bytesRead)
    }
}