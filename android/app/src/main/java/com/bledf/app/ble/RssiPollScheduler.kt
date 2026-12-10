package com.bledf.app.ble

/**
 * One [readRemoteRssi] in flight; next poll only after callback or timeout.
 */
class RssiPollScheduler(private val timeoutMs: Long = 1_000L) {
    enum class PollState { IDLE, IN_FLIGHT }

    var pollState: PollState = PollState.IDLE
        private set
    var stopped: Boolean = false
        private set

    fun resetActive() {
        stopped = false
        pollState = PollState.IDLE
    }

    fun stop() {
        stopped = true
        pollState = PollState.IDLE
    }

    fun canIssuePoll(): Boolean = !stopped && pollState == PollState.IDLE

    fun onPollIssued(): Boolean {
        if (!canIssuePoll()) return false
        pollState = PollState.IN_FLIGHT
        return true
    }

    fun onPollFinished() {
        pollState = PollState.IDLE
    }

    fun pollTimeoutMs(): Long = timeoutMs
}