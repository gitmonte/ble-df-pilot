package com.bledf.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingMachineTest {

    @Test
    fun serviceStartsIdleWithScanOnly() {
        val step = RecordingMachine.onServiceIdle()
        assertTrue(step.state is RecordingState.Idle)
        assertTrue(step.effects.contains(RecordingEffect.EnsureIdleScan))
    }

    @Test
    fun startFromIdleCreatesRecordingWithSessionEffects() {
        val step = RecordingMachine.startRecording(RecordingState.Idle, "s1", 100L)!!
        assertEquals(RecordingState.Recording("s1", 100L), step.state)
        assertTrue(step.effects.contains(RecordingEffect.StartSession))
        assertTrue(step.effects.contains(RecordingEffect.StartRecordingCollectors))
        assertTrue(!step.effects.contains(RecordingEffect.CloseUploadSession))
    }

    @Test
    fun stopFromRecordingDoesNotStartNewSession() {
        val stop = RecordingMachine.stopRecording(RecordingState.Recording("s1", 1L))!!
        assertTrue(stop.state is RecordingState.Stopping)
        assertTrue(stop.effects.contains(RecordingEffect.CloseUploadSession))
        assertTrue(!stop.effects.any { it == RecordingEffect.StartSession })
        val done = RecordingMachine.stopComplete(RecordingState.Stopping("s1"))!!
        assertTrue(done.state is RecordingState.Idle)
        assertTrue(!done.effects.contains(RecordingEffect.StartSession))
        assertTrue(done.effects.contains(RecordingEffect.UploadLeftovers))
    }

    @Test
    fun startIgnoredWhenNotIdle() {
        assertNull(RecordingMachine.startRecording(RecordingState.Recording("x", 1L), "s2", 2L))
    }

    @Test
    fun closeFromIdleStopsService() {
        val step = RecordingMachine.close(RecordingState.Idle)
        assertTrue(step.state is RecordingState.Closing)
        assertTrue(step.effects.contains(RecordingEffect.StopForegroundAndSelf))
    }

    @Test
    fun nativeStartThenPageStartIsSingleSession() {
        val nativeId = "n-20261205-220000-abcdef01"
        val pageId = "walk-20261205"
        val linked = "$pageId-native"
        val recording = RecordingState.Recording(linked, 100L)
        val second = RecordingMachine.planStart(recording, pageId, "other-native", 200L) { it + "-native" }
        assertEquals(StartPlan.NoOp, second)
        val third = RecordingMachine.planStart(recording, null, "other-native", 300L)
        assertEquals(StartPlan.NoOp, third)
    }

    @Test
    fun pageStartThenNativeStartIsSingleSession() {
        val pageId = "walk-page-1"
        val nativeId = "$pageId-native"
        val first = RecordingMachine.planStart(RecordingState.Idle, pageId, "ignored", 1L) { "$it-native" }
        assertTrue(first is StartPlan.Begin)
        assertEquals(nativeId, (first as StartPlan.Begin).nativeSessionId)
        val recording = RecordingState.Recording(nativeId, 10L)
        val again = RecordingMachine.planStart(recording, null, "new-native-id", 20L)
        assertEquals(StartPlan.NoOp, again)
        val resync = RecordingMachine.planStart(recording, pageId, "new-native-id", 30L) { "$it-native" }
        assertEquals(StartPlan.NoOp, resync)
    }
}