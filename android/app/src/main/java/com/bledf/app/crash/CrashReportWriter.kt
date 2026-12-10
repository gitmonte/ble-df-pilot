package com.bledf.app.crash

import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

object CrashReportWriter {
    private val seq = AtomicLong(0)
    private val STAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val ISO_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    data class ReportInput(
        val timestampMs: Long,
        val threadName: String,
        val version: VersionInfo,
        val device: DeviceInfo,
        val throwable: Throwable,
        val crumbs: Breadcrumbs.Snapshot,
    )

    data class VersionInfo(val versionName: String, val versionCode: Long)

    data class DeviceInfo(val model: String, val release: String, val sdkInt: Int)

    fun write(dir: File, input: ReportInput): File {
        return try {
            writeOrThrow(dir, input)
        } catch (_: Throwable) {
            File(dir, "crash-write-failed-${seq.incrementAndGet()}.txt")
        }
    }

    private fun writeOrThrow(dir: File, input: ReportInput): File {
        val zone = ZoneId.systemDefault()
        val instant = Instant.ofEpochMilli(input.timestampMs)
        val zdt = instant.atZone(zone)
        val stamp = STAMP_FMT.format(zdt)
        val unique = "${System.nanoTime()}-${seq.incrementAndGet()}"
        val finalName = "crash-$stamp-$unique.txt"
        val tmp = File(dir, "$finalName.tmp")
        val text = buildText(input, instant, zone)
        dir.mkdirs()
        FileOutputStream(tmp).use { fos ->
            fos.write(text.toByteArray(Charsets.UTF_8))
            fos.flush()
            fos.fd.sync()
        }
        val dest = File(dir, finalName)
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = false)
            tmp.delete()
        }
        return dest
    }

    internal fun buildText(input: ReportInput, instant: Instant, zone: ZoneId): String {
        val sb = StringBuilder(4096)
        sb.append("=== CRASH REPORT ===\n")
        sb.append("timestamp: ").append(ISO_FMT.format(instant.atZone(zone))).append('\n')
        sb.append("timestamp_epoch_ms: ").append(input.timestampMs).append('\n')
        sb.append("thread: ").append(input.threadName).append('\n')
        val ver = input.version
        sb.append("app_version: ").append(ver.versionName).append(" (").append(ver.versionCode).append(")\n")
        val dev = input.device
        sb.append("device: ").append(dev.model).append(" / ").append(dev.release)
            .append(" / SDK ").append(dev.sdkInt).append('\n')
        sb.append('\n')
        val cur = input.crumbs.current
        sb.append("LAST STEP: ")
        if (cur != null) {
            sb.append(Breadcrumbs.formatCurrentStep(cur))
        } else {
            sb.append("(none)")
        }
        sb.append('\n')
        sb.append('\n')
        sb.append("STEP HISTORY (oldest first)\n")
        if (input.crumbs.history.isEmpty()) {
            sb.append("  (empty)\n")
        } else {
            input.crumbs.history.forEach { sb.append(Breadcrumbs.formatStepLine(it)).append('\n') }
        }
        sb.append('\n')
        sb.append("LAST UI ACTIONS (up to 20, oldest first)\n")
        if (input.crumbs.actions.isEmpty()) {
            sb.append("  (empty)\n")
        } else {
            input.crumbs.actions.forEach { sb.append(Breadcrumbs.formatAction(it)).append('\n') }
        }
        sb.append('\n')
        sb.append("=== STACK TRACE ===\n")
        val sw = StringWriter()
        input.throwable.printStackTrace(PrintWriter(sw))
        sb.append(sw.toString())
        return sb.toString()
    }
}