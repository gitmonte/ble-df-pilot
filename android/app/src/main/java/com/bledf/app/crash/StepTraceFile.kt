package com.bledf.app.crash

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

object StepTraceFile {
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bledf-step-trace").apply { isDaemon = true }
    }
    @Volatile
    private var file: File? = null

    fun install(context: Context) {
        file = File(context.filesDir, "step-trace.jsonl")
    }

    fun append(step: String, detail: String) {
        val f = file ?: return
        val wall = System.currentTimeMillis()
        val line = """{"t_wall_ms":$wall,"step":${json(step)},"detail":${json(detail)}}""" + "\n"
        io.execute {
            FileOutputStream(f, true).use { out ->
                out.write(line.toByteArray(Charsets.UTF_8))
            }
        }
    }

    fun flushAndSync() {
        val f = file ?: return
        io.execute {
            FileOutputStream(f, true).use { out ->
                out.fd.sync()
            }
        }
    }

    private fun json(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}