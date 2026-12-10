package com.bledf.app.crash

import java.io.File

class CrashCapture(
    private val dir: File,
    private val version: CrashReportWriter.VersionInfo,
    private val device: CrashReportWriter.DeviceInfo,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {

    @Volatile
    private var handling = false

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (handling) {
            chain(thread, throwable)
            return
        }
        handling = true
        try {
            val input = CrashReportWriter.ReportInput(
                timestampMs = System.currentTimeMillis(),
                threadName = thread.name,
                version = version,
                device = device,
                throwable = throwable,
                crumbs = Breadcrumbs.snapshot(),
            )
            CrashReportWriter.write(dir, input)
        } catch (_: Throwable) {
        }
        chain(thread, throwable)
    }

    private fun chain(thread: Thread, throwable: Throwable) {
        try {
            previous?.uncaughtException(thread, throwable)
        } catch (_: Throwable) {
        }
    }
}