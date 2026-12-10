package com.bledf.app.crash

import android.content.Context
import android.os.Build
import java.io.File

object CrashHandler {

    fun crashDir(context: Context): File {
        val base = context.getExternalFilesDir("crash") ?: File(context.filesDir, "crash")
        base.mkdirs()
        return base
    }

    fun install(context: Context) {
        val dir = crashDir(context)
        val version = readVersion(context)
        val device = CrashReportWriter.DeviceInfo(
            model = Build.MODEL,
            release = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
        )
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(
            CrashCapture(dir, version, device, previous)
        )
    }

    private fun readVersion(context: Context): CrashReportWriter.VersionInfo {
        return try {
            val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
            CrashReportWriter.VersionInfo(
                versionName = pkg.versionName ?: "unknown",
                versionCode = pkg.longVersionCode,
            )
        } catch (_: Throwable) {
            CrashReportWriter.VersionInfo("unknown", 0)
        }
    }
}