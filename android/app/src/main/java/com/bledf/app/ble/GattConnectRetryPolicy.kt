package com.bledf.app.ble

/**
 * Automatic GATT reconnect with backoff for transient failures (max 3).
 */
class GattConnectRetryPolicy(
    private val maxAutoRetries: Int = 3,
    private val backoffMs: List<Long> = listOf(2_000L, 5_000L, 10_000L),
) {

    sealed class FailedOutcome {
        data class ScheduleRetry(val attempts: Int, val delayMs: Long) : FailedOutcome()
        data class GiveUp(val attempts: Int) : FailedOutcome()
    }

    private var failureCount = 0

    fun resetForGattModeEntry() {
        failureCount = 0
    }

    fun resetForTargetChange() {
        failureCount = 0
    }

    fun onConnected() {
        failureCount = 0
    }

    fun onConnectFailed(): FailedOutcome {
        failureCount++
        return if (failureCount <= maxAutoRetries) {
            val delay = backoffMs.getOrElse(failureCount - 1) { backoffMs.last() }
            FailedOutcome.ScheduleRetry(failureCount, delay)
        } else {
            FailedOutcome.GiveUp(failureCount)
        }
    }

    fun isTransient(reason: GattFailureReason?): Boolean = when (reason) {
        GattFailureReason.GATT_ERROR_133,
        GattFailureReason.CONNECT_TIMEOUT,
        GattFailureReason.LINK_LOST,
        -> true
        else -> false
    }
}