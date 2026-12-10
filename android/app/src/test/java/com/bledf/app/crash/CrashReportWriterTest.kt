package com.bledf.app.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class CrashReportWriterTest {

    private lateinit var proofDir: File
    private val version = CrashReportWriter.VersionInfo("0.2.7", 9)
    private val device = CrashReportWriter.DeviceInfo("test-model", "14", 34)

    @Before
    fun wipeProofDir() {
        Breadcrumbs.reset()
        proofDir = File("build/crash-proof")
        proofDir.deleteRecursively()
        proofDir.mkdirs()
    }

    @Test
    fun deliberateCrashCapturesReportAndChainsHandler() {
        Breadcrumbs.step("app_start")
        Breadcrumbs.step("ble_scan_start", "test")
        Breadcrumbs.step("device_selected", "Coros")
        Breadcrumbs.step("target_filter_applied")
        Breadcrumbs.action("tap sessions")
        Breadcrumbs.action("tap photo")

        val chained = AtomicBoolean(false)
        val previous = Thread.UncaughtExceptionHandler { _, _ -> chained.set(true) }
        val capture = CrashCapture(proofDir, version, device, previous)

        val crashThread = Thread({
            throw RuntimeException("deliberate test crash", IllegalStateException("root cause"))
        }, "bledf-test-crash")
        crashThread.uncaughtExceptionHandler = capture
        crashThread.start()
        crashThread.join(10_000)

        assertTrue("previous handler must be chained", chained.get())

        val report = proofDir.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") }
            ?.maxByOrNull { it.lastModified() }
        assertNotNull(report)
        val text = report!!.readText()
        println("CRASH PROOF FILE: ${report.absolutePath}")
        println(text)

        assertTrue(text.contains("thread: bledf-test-crash"))
        assertTrue(text.contains("deliberate test crash"))
        assertTrue(text.contains("Caused by: java.lang.IllegalStateException: root cause"))
        assertTrue(text.contains("app_version: 0.2.7 (9)"))
        assertTrue(text.contains("LAST STEP: target_filter_applied"))
        assertTrue(text.contains("device_selected"))
        assertTrue(text.contains("Coros"))
        assertTrue(text.contains("tap sessions"))
        assertTrue(text.contains("tap photo"))
    }

    @Test
    fun writerDoesNotThrowOnUnwritableDirAndStillChains() {
        val blocked = File.createTempFile("not-a-dir", "")
        try {
            val chained = AtomicBoolean(false)
            val capture = CrashCapture(
                blocked,
                version,
                device,
                Thread.UncaughtExceptionHandler { _, _ -> chained.set(true) },
            )
            val t = Thread({ throw IllegalStateException("x") }, "unwritable-test")
            t.uncaughtExceptionHandler = capture
            t.start()
            t.join(5_000)
            assertTrue(chained.get())
            CrashReportWriter.write(
                blocked,
                sampleInput(RuntimeException("direct write")),
            )
        } finally {
            blocked.delete()
        }
    }

    @Test
    fun twoCrashesInSameSecondProduceTwoFiles() {
        val ts = 1_700_000_000_000L
        val a = CrashReportWriter.write(proofDir, sampleInput(RuntimeException("a"), ts))
        val b = CrashReportWriter.write(proofDir, sampleInput(RuntimeException("b"), ts))
        assertNotEquals(a.name, b.name)
        assertTrue(a.exists())
        assertTrue(b.exists())
    }

    private fun sampleInput(ex: Throwable, timestampMs: Long = System.currentTimeMillis()): CrashReportWriter.ReportInput {
        return CrashReportWriter.ReportInput(
            timestampMs = timestampMs,
            threadName = "test-thread",
            version = version,
            device = device,
            throwable = ex,
            crumbs = Breadcrumbs.snapshot(),
        )
    }
}