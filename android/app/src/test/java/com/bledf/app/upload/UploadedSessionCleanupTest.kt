package com.bledf.app.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UploadedSessionCleanupTest {
    private fun tempRoot(): File = File.createTempFile("sessions", "root").let { it.delete(); it.mkdirs(); it }

    private fun session(root: File, name: String, uploadStatus: String?): File {
        val dir = File(root, name).also { it.mkdirs() }
        File(dir, "records.jsonl").writeText("x".repeat(100))
        File(dir, "$name.wav").writeText("x".repeat(50))
        File(dir, "photo-1.jpg").writeText("x".repeat(10))
        File(dir, "metadata.json").writeText("{\"session_id\":\"$name\"}")
        if (uploadStatus != null) File(dir, "upload-status.txt").writeText(uploadStatus)
        return dir
    }

    @Test
    fun confirmationNeedsOkAndMatchingSessionId() {
        assertTrue(UploadedSessionCleanup.isServerConfirmation("{\"ok\":true,\"session_id\":\"n-1\",\"photos\":[]}", "n-1"))
        assertFalse(UploadedSessionCleanup.isServerConfirmation("{\"ok\":true,\"session_id\":\"n-2\"}", "n-1"))
        assertFalse(UploadedSessionCleanup.isServerConfirmation("{\"ok\":false,\"session_id\":\"n-1\"}", "n-1"))
        assertFalse(UploadedSessionCleanup.isServerConfirmation("", "n-1"))
    }

    @Test
    fun deletesBulkFilesButKeepsReceipt() {
        val root = tempRoot()
        try {
            val dir = session(root, "n-1", "200 uploaded n-1")
            assertEquals(160L, UploadedSessionCleanup.deleteUploadedBulk(dir))
            assertFalse(File(dir, "records.jsonl").exists())
            assertTrue(File(dir, "metadata.json").exists())
            assertTrue(File(dir, "upload-status.txt").exists())
            assertFalse(LeftoverSessions.hasContent(dir))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun purgeOnlyTouchesUploadedNonCurrentSessions() {
        val root = tempRoot()
        try {
            val uploaded = session(root, "n-uploaded", "200 uploaded n-uploaded")
            val failed = session(root, "n-failed", "upload failed: timeout")
            val pending = session(root, "n-pending", null)
            val current = session(root, "n-current", "200 uploaded n-current")
            UploadedSessionCleanup.purgeUploaded(root, "n-current")
            assertFalse(File(uploaded, "records.jsonl").exists())
            assertTrue(File(failed, "records.jsonl").exists())
            assertTrue(File(pending, "records.jsonl").exists())
            assertTrue(File(current, "records.jsonl").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun oldReceiptsAreRemoved() {
        val root = tempRoot()
        try {
            val old = session(root, "n-old", "200 uploaded n-old")
            old.setLastModified(1_000L)
            UploadedSessionCleanup.purgeUploaded(root, null, nowMs = 1_000L + 31L * 24L * 60L * 60L * 1000L)
            assertFalse(old.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
