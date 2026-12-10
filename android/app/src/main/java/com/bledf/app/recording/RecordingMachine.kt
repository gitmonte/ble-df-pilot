package com.bledf.app.recording

import com.bledf.app.util.SessionIds

/**
 * Pure recording lifecycle: Idle (scan only) ↔ Recording session; Close is terminal for the service.
 */
sealed class RecordingState {
    object Idle : RecordingState()
    data class Recording(val sessionId: String, val startedAtMs: Long) : RecordingState()
    data class Stopping(val sessionId: String) : RecordingState()
    object Closing : RecordingState()
}

enum class RecordingEffect {
    EnsureIdleScan,
    StartRecordingCollectors,
    StopRecordingCollectors,
    StartSession,
    CloseUploadSession,
    UploadLeftovers,
    StopScanAndGatt,
    StopForegroundAndSelf,
}

data class RecordingStep(val state: RecordingState, val effects: List<RecordingEffect>)

sealed class StartPlan {
    data object NoOp : StartPlan()
    data class Begin(
        val nativeSessionId: String,
        val linkedPageId: String?,
        val startedAtMs: Long,
    ) : StartPlan()
}

object RecordingMachine {

    fun planStart(
        state: RecordingState,
        pageSessionId: String?,
        newNativeId: String,
        startedAtMs: Long,
        linkPageToNative: (String) -> String = SessionIds::nativeLinked,
    ): StartPlan? {
        val pageId = pageSessionId?.trim()?.takeIf { it.isNotEmpty() }
        return when (state) {
            is RecordingState.Recording -> {
                if (pageId == null) StartPlan.NoOp
                else {
                    val linked = linkPageToNative(pageId)
                    if (linked == state.sessionId) StartPlan.NoOp else null
                }
            }
            is RecordingState.Idle -> {
                val nativeId = pageId?.let { linkPageToNative(it) } ?: newNativeId
                StartPlan.Begin(nativeId, pageId, startedAtMs)
            }
            else -> null
        }
    }

    fun recordingStepForBegin(plan: StartPlan.Begin): RecordingStep? =
        startRecording(RecordingState.Idle, plan.nativeSessionId, plan.startedAtMs)

    fun activeNativeSessionId(state: RecordingState): String? = when (state) {
        is RecordingState.Recording -> state.sessionId
        is RecordingState.Stopping -> state.sessionId
        else -> null
    }
    fun onServiceIdle(): RecordingStep = RecordingStep(RecordingState.Idle, listOf(RecordingEffect.EnsureIdleScan))

    fun startRecording(
        state: RecordingState,
        sessionId: String,
        startedAtMs: Long,
    ): RecordingStep? {
        if (state !is RecordingState.Idle) return null
        return RecordingStep(
            RecordingState.Recording(sessionId, startedAtMs),
            listOf(
                RecordingEffect.StartSession,
                RecordingEffect.StartRecordingCollectors,
            ),
        )
    }

    fun stopRecording(state: RecordingState): RecordingStep? = when (state) {
        is RecordingState.Recording -> RecordingStep(
            RecordingState.Stopping(state.sessionId),
            listOf(
                RecordingEffect.StopRecordingCollectors,
                RecordingEffect.CloseUploadSession,
            ),
        )
        is RecordingState.Stopping -> null
        is RecordingState.Idle -> RecordingStep(state, listOf(RecordingEffect.UploadLeftovers))
        is RecordingState.Closing -> null
    }

    fun stopComplete(state: RecordingState): RecordingStep? = when (state) {
        is RecordingState.Stopping -> RecordingStep(
            RecordingState.Idle,
            listOf(
                RecordingEffect.EnsureIdleScan,
                RecordingEffect.UploadLeftovers,
            ),
        )
        else -> null
    }

    fun close(state: RecordingState): RecordingStep = when (state) {
        is RecordingState.Recording -> RecordingStep(
            RecordingState.Closing,
            listOf(
                RecordingEffect.StopRecordingCollectors,
                RecordingEffect.CloseUploadSession,
                RecordingEffect.StopScanAndGatt,
                RecordingEffect.StopForegroundAndSelf,
            ),
        )
        is RecordingState.Stopping -> RecordingStep(
            RecordingState.Closing,
            listOf(
                RecordingEffect.StopScanAndGatt,
                RecordingEffect.StopForegroundAndSelf,
            ),
        )
        else -> RecordingStep(
            RecordingState.Closing,
            listOf(
                RecordingEffect.StopScanAndGatt,
                RecordingEffect.StopForegroundAndSelf,
            ),
        )
    }

    fun displayLabel(state: RecordingState): String = when (state) {
        is RecordingState.Idle -> "Idle — scanning only"
        is RecordingState.Recording -> "Recording ${state.sessionId}"
        is RecordingState.Stopping -> "Stopping ${state.sessionId}"
        is RecordingState.Closing -> "Closing"
    }
}