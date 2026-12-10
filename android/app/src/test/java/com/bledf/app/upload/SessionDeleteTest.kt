package com.bledf.app.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SessionDeleteTest {

    @Test
    fun planSkipsActiveAndBuildsConfirmation() {
        val root = File(System.getProperty("java.io.tmpdir"), "bledf-del-plan-${System.nanoTime()}")
        root.mkdirs()
        try {
            val d1 = File(root, "n-old").also { it.mkdirs(); File(it, "records.jsonl").writeText("x\n") }
            val d2 = File(root, "n-current").also { it.mkdirs(); File(it, "records.jsonl").writeText("y\n") }
            val saved = listOf(
                LeftoverSessions.SavedSession("n-old", d1, null, 1L, "not uploaded", false, false),
                LeftoverSessions.SavedSession("n-current", d2, null, 1L, "recording", false, true),
            )
            val plan = SessionDelete.buildPlan(saved, setOf("n-old", "n-current"), deleteAll = false)
            assertEquals("n-current", plan.skippedActiveId)
            assertEquals(1, plan.deleteCount)
            assertEquals(1, plan.notUploadedAmongDelete)
            assertEquals("1 sessions, 1 not uploaded yet. Delete permanently?", SessionDelete.confirmationText(plan))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deleteRemovesOnlyChosenDirs() {
        val root = File(System.getProperty("java.io.tmpdir"), "bledf-del-exec-${System.nanoTime()}")
        root.mkdirs()
        try {
            val keep = File(root, "keep").also { it.mkdirs(); File(it, "a.txt").writeText("stay") }
            val gone = File(root, "gone").also { it.mkdirs(); File(it, "b.txt").writeText("bye") }
            val n = SessionDelete.deleteSessionDirs(listOf(gone))
            assertEquals(1, n)
            assertTrue(keep.isDirectory)
            assertFalse(gone.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}