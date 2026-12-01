package org.bledf.app

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

object AppStatus {
    data class Snapshot(
        val bleAdsPerSec: Double,
        val wifiScansPerMin: Double,
        val gpsAccuracyM: Double?,
        val uploadState: String,
        val sessionId: String?,
        val bleNote: String,
        val targetFilter: String,
        val micNote: String
    )

    fun interface Listener {
        fun onStatus(snapshot: Snapshot)
    }

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val bleAdsWindow = AtomicInteger(0)
    private val wifiScansWindow = AtomicInteger(0)
    private val lastWindowMs = AtomicLong(System.currentTimeMillis())
    private val bleAdsPerSec = AtomicReference(0.0)
    private val wifiScansPerMin = AtomicReference(0.0)
    private val gpsAccuracyM = AtomicReference<Double?>(null)
    private val uploadState = AtomicReference("idle")
    private val sessionId = AtomicReference<String?>(null)
    private val bleNote = AtomicReference("BLE starting")
    private val targetFilter = AtomicReference("(all devices logged)")
    private val micNote = AtomicReference("mic off")

    fun addListener(listener: Listener) {
        listeners.add(listener)
        listener.onStatus(snapshot())
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun noteBleAd() {
        bleAdsWindow.incrementAndGet()
        rollWindow()
    }

    fun noteWifiScan() {
        wifiScansWindow.incrementAndGet()
        rollWindow()
    }

    fun setGpsAccuracy(meters: Double?) {
        gpsAccuracyM.set(meters)
        emit()
    }

    fun setUploadState(state: String) {
        uploadState.set(state)
        emit()
    }

    fun setSessionId(id: String?) {
        sessionId.set(id)
        emit()
    }

    fun setBleNote(note: String) {
        bleNote.set(note)
        emit()
    }

    fun setTargetFilter(filter: String) {
        targetFilter.set(if (filter.isBlank()) "(all devices logged)" else filter)
        emit()
    }

    fun setMicNote(note: String) {
        micNote.set(note)
        emit()
    }

    fun snapshot(): Snapshot {
        rollWindow()
        return Snapshot(
            bleAdsPerSec = bleAdsPerSec.get(),
            wifiScansPerMin = wifiScansPerMin.get(),
            gpsAccuracyM = gpsAccuracyM.get(),
            uploadState = uploadState.get(),
            sessionId = sessionId.get(),
            bleNote = bleNote.get(),
            targetFilter = targetFilter.get(),
            micNote = micNote.get()
        )
    }

    fun format(s: Snapshot): String {
        val acc = s.gpsAccuracyM?.let { String.format("%.0f m", it) } ?: "GPS —"
        val ads = String.format("%.1f ads/s", s.bleAdsPerSec)
        val wifi = String.format("%.1f wifi/min", s.wifiScansPerMin)
        val session = s.sessionId ?: "no session"
        return "$ads  ·  $wifi  ·  $acc  ·  ${s.uploadState}\n$session  ·  ${s.bleNote}  ·  ${s.micNote}  ·  target ${s.targetFilter}"
    }

    private fun rollWindow() {
        val now = System.currentTimeMillis()
        val last = lastWindowMs.get()
        val dt = now - last
        if (dt < 1000L) return
        if (!lastWindowMs.compareAndSet(last, now)) return
        val seconds = dt / 1000.0
        bleAdsPerSec.set(bleAdsWindow.getAndSet(0) / seconds)
        wifiScansPerMin.set(wifiScansWindow.getAndSet(0) / seconds * 60.0)
        emit()
    }

    private fun emit() {
        val snap = Snapshot(
            bleAdsPerSec = bleAdsPerSec.get(),
            wifiScansPerMin = wifiScansPerMin.get(),
            gpsAccuracyM = gpsAccuracyM.get(),
            uploadState = uploadState.get(),
            sessionId = sessionId.get(),
            bleNote = bleNote.get(),
            targetFilter = targetFilter.get(),
            micNote = micNote.get()
        )
        listeners.forEach { it.onStatus(snap) }
    }
}
