package com.bledf.app.upload

import java.io.File

object UploadedSessionCleanup {
    private const val RECEIPT_MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L
    private val bulkExtensions = listOf(".jsonl", ".wav", ".jpg", ".jpeg")

    fun isServerConfirmation(responseText: String, sessionId: String): Boolean {
        val okTrue = Regex("\"ok\"\\s*:\\s*true").containsMatchIn(responseText)
        val echoedId = Regex("\"session_id\"\\s*:\\s*\"([^\"]*)\"").find(responseText)?.groupValues?.get(1)
        return okTrue && echoedId == sessionId
    }

    fun isBulkFile(file: File): Boolean {
        if (!file.isFile) return false
        return bulkExtensions.any { file.name.endsWith(it, ignoreCase = true) }
    }

    fun deleteUploadedBulk(sessionDir: File): Long {
        val bulkFiles = sessionDir.listFiles { f -> isBulkFile(f) } ?: return 0L
        var freedBytes = 0L
        for (file in bulkFiles) {
            val size = file.length()
            if (file.delete()) freedBytes += size
        }
        return freedBytes
    }

    fun purgeUploaded(sessionsRoot: File, currentSessionId: String?, nowMs: Long = System.currentTimeMillis()): Long {
        var freedBytes = 0L
        for (dir in LeftoverSessions.candidateDirs(sessionsRoot)) {
            if (dir.name == currentSessionId) continue
            if (!LeftoverSessions.wasUploaded(dir)) continue
            val receiptAgeMs = nowMs - dir.lastModified()
            freedBytes += deleteUploadedBulk(dir)
            if (receiptAgeMs > RECEIPT_MAX_AGE_MS) dir.deleteRecursively()
        }
        return freedBytes
    }
}
