package com.bledf.app

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.bledf.app.crash.bcStep
import com.bledf.app.upload.LeftoverSessions
import com.bledf.app.upload.SessionDelete
import com.bledf.app.util.SystemBarInsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class SessionListActivity : AppCompatActivity() {
    private var service: CollectorService? = null
    private var bound = false
    private lateinit var listView: ListView
    private lateinit var summary: TextView
    private val rows = ArrayList<String>()
    private var savedSessions = emptyList<LeftoverSessions.SavedSession>()
    private var adapter: ArrayAdapter<String>? = null
    private val fmt = SimpleDateFormat("h:mm:ss a", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("America/Chicago")
    }
    private var deleteThread: HandlerThread? = null
    private var deleteHandler: Handler? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as CollectorService.LocalBinder).service()
            bound = true
            refresh()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_session_list)
        SystemBarInsets.applyTo(findViewById(R.id.sessionListRoot))
        summary = findViewById(R.id.sessionListSummary)
        listView = findViewById(R.id.sessionList)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, rows)
        listView.adapter = adapter
        listView.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        findViewById<Button>(R.id.btnUploadAll).setOnClickListener {
            summary.text = "Uploading unsent sessions…"
            service?.requestUploadAll { ok, msg ->
                runOnUiThread {
                    summary.text = msg
                    refresh()
                }
            }
        }
        findViewById<Button>(R.id.btnRefreshSessions).setOnClickListener { refresh() }
        findViewById<Button>(R.id.btnDeleteSelected).setOnClickListener { confirmDelete(deleteAll = false) }
        findViewById<Button>(R.id.btnDeleteAll).setOnClickListener { confirmDelete(deleteAll = true) }
        val intent = Intent(this, CollectorService::class.java)
        bindService(intent, connection, BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        deleteThread?.quitSafely()
        deleteThread = null
        deleteHandler = null
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    private fun selectedIds(): Set<String> {
        val out = LinkedHashSet<String>()
        val checked = listView.checkedItemPositions
        for (i in 0 until checked.size()) {
            if (!checked.valueAt(i)) continue
            val idx = checked.keyAt(i)
            if (idx in savedSessions.indices) out.add(savedSessions[idx].id)
        }
        return out
    }

    private fun confirmDelete(deleteAll: Boolean) {
        val selected = if (deleteAll) emptySet() else selectedIds()
        if (!deleteAll && selected.isEmpty()) {
            summary.text = "Select one or more sessions to delete."
            return
        }
        val plan = SessionDelete.buildPlan(savedSessions, selected, deleteAll)
        if (plan.deleteCount == 0) {
            val skip = plan.skippedActiveId
            summary.text = if (skip != null) {
                "Nothing to delete — the recording session ($skip) cannot be removed."
            } else {
                "Nothing to delete."
            }
            return
        }
        AlertDialog.Builder(this)
            .setMessage(SessionDelete.confirmationText(plan))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete_permanently) { _, _ -> runDelete(plan) }
            .show()
    }

    private fun deleteWorker(): Handler {
        var h = deleteHandler
        if (h != null) return h
        val thread = HandlerThread("session-delete").also { it.start() }
        deleteThread = thread
        return Handler(thread.looper).also { deleteHandler = it }
    }

    private fun runDelete(plan: SessionDelete.DeletePlan) {
        summary.text = "Deleting ${plan.deleteCount} session(s)…"
        val dirs = plan.dirsToDelete.toList()
        val skipped = plan.skippedActiveId
        deleteWorker().post {
            val removed = SessionDelete.deleteSessionDirs(dirs)
            bcStep("sessions_deleted", removed.toString())
            runOnUiThread {
                listView.clearChoices()
                val parts = mutableListOf("Deleted $removed session(s).")
                if (skipped != null) {
                    parts.add("Skipped recording session $skipped.")
                }
                summary.text = parts.joinToString(" ")
                refresh()
            }
        }
    }

    private fun refresh() {
        val svc = service
        val currentId = svc?.currentSessionId()
        val root = svc?.sessionsRoot() ?: java.io.File(filesDir, "sessions")
        savedSessions = LeftoverSessions.listSaved(root, currentId)
        val pending = savedSessions.count { !it.uploaded && !it.isCurrent && it.bytes > 0 }
        rows.clear()
        savedSessions.forEach { s ->
            val whenText = s.startedAtMs?.let { fmt.format(Date(it)) + " CT" } ?: "unknown start"
            val size = formatBytes(s.bytes)
            val state = when {
                s.isCurrent -> "recording"
                s.uploaded -> "uploaded"
                else -> s.uploadStatus
            }
            rows.add("${s.id}\n$whenText  ·  $size  ·  $state")
        }
        adapter?.notifyDataSetChanged()
        summary.text = if (savedSessions.isEmpty()) {
            "No saved sessions on this phone."
        } else {
            "${savedSessions.size} session(s) on the phone, $pending waiting to upload."
        }
    }

    private fun formatBytes(n: Long): String {
        if (n < 1024) return "$n B"
        if (n < 1024 * 1024) return "${n / 1024} KB"
        return String.format(Locale.US, "%.1f MB", n / (1024.0 * 1024.0))
    }
}