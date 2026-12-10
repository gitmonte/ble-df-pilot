package com.bledf.app.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CrashFilesTest {

    @Test
    fun listPendingNewestFirstMax10() {
        val dir = File.createTempFile("crash-list", "").apply { delete(); mkdirs() }
        try {
            val older = File(dir, "crash-20250101-120000-a.txt")
            val newer = File(dir, "crash-20250102-120000-b.txt")
            older.writeText("old")
            newer.writeText("new")
            older.setLastModified(1_000L)
            newer.setLastModified(2_000L)
            File(dir, "crash-skip.txt.sent").writeText("sent")
            File(dir, "crash-pending.txt.tmp").writeText("tmp")
            val listed = CrashFiles.listPending(dir, max = 10)
            assertEquals(2, listed.size)
            assertEquals(newer.name, listed[0].name)
            assertEquals(older.name, listed[1].name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun listPendingCapsAt10() {
        val dir = File.createTempFile("crash-cap", "").apply { delete(); mkdirs() }
        try {
            repeat(12) { i ->
                val f = File(dir, "crash-20250101-120000-$i.txt")
                f.writeText("$i")
                f.setLastModified(i.toLong())
            }
            assertEquals(10, CrashFiles.listPending(dir, max = 10).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun markSentRenamesFile() {
        val dir = File.createTempFile("crash-sent", "").apply { delete(); mkdirs() }
        try {
            val file = File(dir, "crash-20250101-120000-x.txt")
            file.writeText("body")
            CrashFiles.markSent(file)
            assertFalse(file.exists())
            assertTrue(File(dir, "${file.name}.sent").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionIdForSanitizes() {
        val file = File("crash-weird chars!.txt")
        val id = CrashFiles.sessionIdFor(file)
        assertTrue(id.matches(Regex("^[A-Za-z0-9._\\-]{1,128}$")))
        assertTrue(id.startsWith("crash-"))
    }

    @Test
    fun metadataAndRecordsLine() {
        assertEquals(
            """{"session_id":"crash-test","type":"crash","app_version":"0.2.7 (9)","source":"native"}""",
            CrashFiles.buildMetadata("crash-test", "0.2.7 (9)"),
        )
        assertEquals(
            """{"type":"crash","source":"native","payload":{"filename":"crash-1.txt","text":"stack here"}}""" + "\n",
            CrashFiles.buildRecordsLine("crash-1.txt", "stack here"),
        )
        assertEquals(
            "{\"type\":\"crash\",\"source\":\"native\",\"payload\":{\"filename\":\"f.txt\",\"text\":\"a\\\"b\\\\c\\n\"}}\n",
            CrashFiles.buildRecordsLine("f.txt", "a\"b\\c\n"),
        )
    }
}