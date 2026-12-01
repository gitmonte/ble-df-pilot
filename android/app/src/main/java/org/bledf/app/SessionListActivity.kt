package org.bledf.app

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.bledf.app.upload.LeftoverSessions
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
    private var adapter: ArrayAdapter<String>? = null
    private val fmt = SimpleDateFormat("h:mm:ss a", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }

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
        summary = findViewById(R.id.sessionListSummary)
        listView = findViewById(R.id.sessionList)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        listView.adapter = adapter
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
        val intent = Intent(this, CollectorService::class.java)
        bindService(intent, connection, BIND_AUTO_CREATE)
    }

    override fun onDestroy() {
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    private fun refresh() {
        val svc = service
        val currentId = svc?.currentSessionId()
        val root = svc?.sessionsRoot() ?: java.io.File(filesDir, "sessions")
        val saved = LeftoverSessions.listSaved(root, currentId)
        val pending = saved.count { !it.uploaded && !it.isCurrent && it.bytes > 0 }
        rows.clear()
        saved.forEach { s ->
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
        summary.text = if (saved.isEmpty()) {
            "No saved sessions on this phone."
        } else {
            "${saved.size} session(s) on the phone, $pending waiting to upload."
        }
    }

    private fun formatBytes(n: Long): String {
        if (n < 1024) return "$n B"
        if (n < 1024 * 1024) return "${n / 1024} KB"
        return String.format(Locale.US, "%.1f MB", n / (1024.0 * 1024.0))
    }
}
