package org.bledf.app.upload

import org.bledf.app.log.SessionLogger
import org.bledf.app.util.WavPcm
import java.io.File

object LeftoverSessions {
    data class SavedSession(
        val id: String,
        val dir: File,
        val startedAtMs: Long?,
        val bytes: Long,
        val uploadStatus: String,
        val uploaded: Boolean,
        val isCurrent: Boolean
    )

    fun candidateDirs(sessionsRoot: File): List<File> {
        if (!sessionsRoot.isDirectory) return emptyList()
        return sessionsRoot.listFiles { f -> f.isDirectory }?.sortedBy { it.name }?.toList()
            ?: emptyList()
    }

    fun statusText(dir: File): String {
        val status = File(dir, "upload-status.txt")
        if (!status.isFile) return "not uploaded"
        return runCatching { status.readText().trim() }.getOrElse { "not uploaded" }.ifBlank { "not uploaded" }
    }

    fun wasUploaded(dir: File): Boolean {
        val text = statusText(dir)
        return text.startsWith("200")
    }

    fun hasContent(dir: File): Boolean {
        val records = File(dir, "records.jsonl")
        if (records.isFile && records.length() > 0L) return true
        val files = dir.listFiles() ?: return false
        return files.any { f ->
            f.isFile && f.length() > 0L && (
                (f.name.endsWith(".wav", ignoreCase = true) && f.length() > WavPcm.HEADER_SIZE) ||
                    f.name.endsWith(".jpg", ignoreCase = true)
                )
        }
    }

    fun needsUpload(dir: File, currentSessionId: String? = null): Boolean {
        if (currentSessionId != null && dir.name == currentSessionId) return false
        if (wasUploaded(dir)) return false
        return hasContent(dir)
    }

    fun dirSize(dir: File): Long {
        if (!dir.isDirectory) return 0L
        return dir.walkTopDown().filter { it.isFile }.map { it.length() }.sum()
    }

    fun startedAtMs(dir: File): Long? {
        val meta = File(dir, "metadata.json")
        if (!meta.isFile) return null
        val text = runCatching { meta.readText() }.getOrNull() ?: return null
        val raw = jsonNumberField(text, "started_at_phone_ms") ?: return null
        return raw.toLongOrNull()
    }

    fun listSaved(sessionsRoot: File, currentSessionId: String? = null): List<SavedSession> {
        return candidateDirs(sessionsRoot).map { dir ->
            val uploaded = wasUploaded(dir)
            SavedSession(
                id = dir.name,
                dir = dir,
                startedAtMs = startedAtMs(dir),
                bytes = dirSize(dir),
                uploadStatus = when {
                    currentSessionId != null && dir.name == currentSessionId -> "recording"
                    uploaded -> statusText(dir)
                    else -> statusText(dir).let { if (it == "not uploaded") it else it }
                },
                uploaded = uploaded,
                isCurrent = currentSessionId != null && dir.name == currentSessionId
            )
        }.sortedByDescending { it.startedAtMs ?: 0L }
    }

    fun prepareForUpload(
        dirs: List<File>,
        currentSessionId: String? = null
    ): List<SessionLogger.SessionFiles> {
        val out = ArrayList<SessionLogger.SessionFiles>()
        for (dir in dirs) {
            if (!needsUpload(dir, currentSessionId)) continue
            val sessionId = dir.name
            val records = File(dir, "records.jsonl")
            val metadata = File(dir, "metadata.json")
            val audio = dir.listFiles { f ->
                f.isFile && f.name.endsWith(".wav", ignoreCase = true)
            }?.maxByOrNull { it.length() } ?: File(dir, "$sessionId.wav")
            WavPcm.repairHeaderIfNeeded(audio)
            ensureMetadata(sessionId, records, metadata, audio)
            out.add(
                SessionLogger.SessionFiles(
                    sessionId = sessionId,
                    dir = dir,
                    records = records,
                    metadata = metadata,
                    audio = audio,
                    linkedPageId = jsonStringField(
                        if (metadata.isFile) runCatching { metadata.readText() }.getOrElse { "" } else "",
                        "linked_session_id"
                    )
                )
            )
        }
        return out
    }

    private fun jsonStringField(text: String, key: String): String? {
        if (text.isEmpty()) return null
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"([^\"]*)\"").find(text)
        return m?.groupValues?.get(1)?.ifBlank { null }
    }

    private fun jsonNumberField(text: String, key: String): String? {
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*(-?\\d+)").find(text)
        return m?.groupValues?.get(1)
    }

    private fun ensureMetadata(
        sessionId: String,
        records: File,
        metadata: File,
        audio: File
    ) {
        val text = if (metadata.isFile && metadata.length() > 0L) {
            runCatching { metadata.readText() }.getOrNull()
        } else null
        if (text != null && jsonStringField(text, "session_id") == sessionId) return
        val count = if (records.isFile && records.length() > 0L) {
            records.readLines().count { it.isNotBlank() }
        } else 0
        val safeId = sessionId.replace("\\", "").replace("\"", "")
        val safeAudio = audio.name.replace("\\", "").replace("\"", "")
        metadata.writeText(
            """{"session_id":"$safeId","source":"native","app_version":"0.2.3","record_count":$count,"audio_filename":"$safeAudio"}"""
        )
    }
}
