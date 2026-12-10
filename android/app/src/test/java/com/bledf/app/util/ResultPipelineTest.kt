package com.bledf.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ResultPipelineTest {

  data class GpsFix(val lat: Double, val lon: Double, val accuracy: Double?)
  data class WifiScan(val count: Int, val networks: List<String>)

  @Test
  fun gpsStyleCallbackRunsOffSubmitThreadAndPublishesProcessedResult() {
    val submitThread = Thread.currentThread()
    val processThread = AtomicReference<String>()
    val publishedResult = AtomicReference<Double?>()
    val uiLatch = CountDownLatch(1)
    val processLatch = CountDownLatch(1)

    val pipeline = ResultPipeline<GpsFix, Double?>(
        "bledf-test-gps",
        { raw ->
          processThread.set(Thread.currentThread().name)
          println(
              "ResultPipelineTest GPS process thread=${processThread.get()} submit thread=${submitThread.name}"
          )
          processLatch.countDown()
          raw.accuracy
        },
        { runnable -> runnable.run() },
        { result ->
          publishedResult.set(result)
          uiLatch.countDown()
        }
    )

    pipeline.submit(GpsFix(1.0, 2.0, 12.5))
    assertTrue(processLatch.await(2, TimeUnit.SECONDS))
    assertTrue(uiLatch.await(2, TimeUnit.SECONDS))

    assertEquals("bledf-test-gps", processThread.get())
    assertNotEquals(submitThread.name, processThread.get())
    assertEquals(12.5, publishedResult.get()!!, 0.0)

    pipeline.close()
  }

  @Test
  fun wifiStyleCallbackDeliversFinishedResultNotRaw() {
    val processThread = AtomicReference<String>()
    val rawSeenOnUi = AtomicReference<WifiScan?>(WifiScan(0, emptyList()))
    val uiDelivered = AtomicReference<String?>(null)
    val latch = CountDownLatch(1)

    val pipeline = ResultPipeline<WifiScan, String>(
        "bledf-test-wifi",
        { raw ->
          processThread.set(Thread.currentThread().name)
          println(
              "ResultPipelineTest Wi-Fi process thread=${processThread.get()} submit thread=${Thread.currentThread().name}"
          )
          "scan:${raw.count}"
        },
        { runnable -> runnable.run() },
        { summary ->
          rawSeenOnUi.set(null)
          uiDelivered.set(summary)
          latch.countDown()
        }
    )

    pipeline.submit(WifiScan(3, listOf("net-a", "net-b")))
    assertTrue(latch.await(2, TimeUnit.SECONDS))

    assertEquals("bledf-test-wifi", processThread.get())
    assertEquals("scan:3", uiDelivered.get())
    assertNull(rawSeenOnUi.get())

    pipeline.close()
  }

  @Test
  fun submitAfterCloseIsNoOp() {
    val delivered = AtomicReference<Int?>(-1)
    val pipeline = ResultPipeline<Int, Int>(
        "bledf-test-close",
        { it },
        { runnable -> runnable.run() },
        { delivered.set(it) }
    )
    pipeline.close()
    pipeline.submit(42)
    Thread.sleep(200)
    assertEquals(-1, delivered.get())
  }

  @Test
  fun exceptionInProcessDoesNotStopLaterSubmissions() {
    val calls = java.util.concurrent.atomic.AtomicInteger(0)
    val latch = CountDownLatch(1)

    val pipeline = ResultPipeline<Int, Int>(
        "bledf-test-exc",
        { raw ->
          if (calls.incrementAndGet() == 1) {
            throw RuntimeException("boom")
          }
          raw
        },
        { runnable -> runnable.run() },
        {
          if (it == 2) latch.countDown()
        }
    )

    pipeline.submit(1)
    pipeline.submit(2)
    assertTrue(latch.await(2, TimeUnit.SECONDS))
    assertEquals(2, calls.get())

    pipeline.close()
  }
}