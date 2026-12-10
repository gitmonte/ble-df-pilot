package com.bledf.app.upload

import com.bledf.app.util.WavPcm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class LeftoverSessionsTest {
    private fun dir(root: File, name: String): File = File(root, name).also { it.mkdirs() }

    @Test
    fun skipsCurrentUploadedAndEmpty() {
        val root = File.createTempFile("sessions", "root").let { it.delete(); it.mkdirs(); it }
        try {
            val current = dir(root, "n-current")
            File(current, "records.jsonl").writeText("{\"type\":\"event\"}\n")

            val uploaded = dir(root, "s-uploaded")
            File(uploaded, "records.jsonl").writeText("{\"type\":\"event\"}\n")
            File(uploaded, "upload-status.txt").writeText("200 uploaded s-uploaded")

            val empty = dir(root, "n-empty")
            File(empty, "records.jsonl").writeText("")

            val leftover = dir(root, "s-walk")
            File(leftover, "records.jsonl").writeText("{\"type\":\"ble\"}\n")
            File(leftover, "metadata.json").writeText("{\"session_id\":\"s-walk\",\"source\":\"native\"}")

            val failed = dir(root, "s-failed")
            File(failed, "records.jsonl").writeText("{\"type\":\"ble\"}\n")
            File(failed, "upload-status.txt").writeText("upload failed: Java heap space")

            val dirs = LeftoverSessions.candidateDirs(root)
            val ready = LeftoverSessions.prepareForUpload(dirs, currentSessionId = "n-current")
            assertEquals(listOf("s-failed", "s-walk"), ready.map { it.sessionId }.sorted())
            assertFalse(LeftoverSessions.wasUploaded(leftover))
            assertTrue(LeftoverSessions.wasUploaded(uploaded))
            assertFalse(LeftoverSessions.hasContent(empty))
            assertTrue(LeftoverSessions.needsUpload(failed, "n-current"))
            assertFalse(LeftoverSessions.needsUpload(uploaded, "n-current"))
            assertFalse(LeftoverSessions.needsUpload(current, "n-current"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun listSavedShowsStatusAndDoesNotDelete() {
        val root = File.createTempFile("sessions", "list").let { it.delete(); it.mkdirs(); it }
        try {
            val rec = dir(root, "s-keep")
            File(rec, "records.jsonl").writeText("{\"type\":\"ble\"}\n")
            File(rec, "metadata.json").writeText("{\"session_id\":\"s-keep\",\"started_at_phone_ms\":1796109168842}")
            File(rec, "upload-status.txt").writeText("upload failed: HTTP 413")
            val listed = LeftoverSessions.listSaved(root, currentSessionId = null)
            assertEquals(1, listed.size)
            assertEquals("s-keep", listed[0].id)
            assertFalse(listed[0].uploaded)
            assertTrue(listed[0].bytes > 0)
            assertTrue(rec.exists())
            assertEquals("upload failed: HTTP 413", listed[0].uploadStatus)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun repairsUnfinalizedWavAndKeepsLeftover() {
        val root = File.createTempFile("sessions", "wav").let { it.delete(); it.mkdirs(); it }
        try {
            val leftover = dir(root, "s-wav")
            File(leftover, "records.jsonl").writeText("{\"type\":\"event\"}\n")
            val wav = File(leftover, "s-wav.wav")
            RandomAccessFile(wav, "rw").use { raf ->
                WavPcm.writeHeader(raf, 0)
                raf.seek(WavPcm.HEADER_SIZE.toLong())
                raf.write(ByteArray(32000))
            }
            val ready = LeftoverSessions.prepareForUpload(listOf(leftover))
            assertEquals(1, ready.size)
            assertTrue(WavPcm.repairHeaderIfNeeded(wav).not())
            RandomAccessFile(wav, "r").use { raf ->
                raf.seek(40)
                val buf = ByteArray(4)
                raf.readFully(buf)
                val declared = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
                assertEquals(32000, declared)
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
