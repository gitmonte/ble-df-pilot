package com.bledf.app.bridge

import android.webkit.JavascriptInterface
import com.bledf.app.AppStatus
import com.bledf.app.CollectorService
import com.bledf.app.crash.bcStep

class NativeJsBridge(
    private val service: () -> CollectorService?,
    private val host: Host
) {

    fun interface Host {
        fun onBridgeCommand(command: String)
    }

    @JavascriptInterface
    fun startRecording(sessionId: String) {
        bcStep("start_recording", sessionId.take(80))
        val sid = sessionId.ifBlank { null }
        service()?.requestStartRecording(sid)
    }

    @JavascriptInterface
    fun sessionStarted(sessionId: String) {
        bcStep("session_started", sessionId.take(80))
        val sid = sessionId.ifBlank { null }
        service()?.requestStartRecording(sid)
    }

    @JavascriptInterface
    fun sessionStopped(sessionId: String) {
        bcStep("session_stopped", sessionId.take(80))
        service()?.onPageSessionStopped(sessionId)
    }

    @JavascriptInterface
    fun setTarget(filter: String) {
        bcStep("device_selected", filter.take(80))
        service()?.setTargetFilter(filter)
    }

    @JavascriptInterface
    fun setTargetDevice(json: String) {
        bcStep("set_target_device", json.take(80))
        service()?.setTargetDevice(json)
    }

    @JavascriptInterface
    fun setTargetDeviceType(type: String) {
        service()?.setTargetDeviceType(type)
    }

    @JavascriptInterface
    fun watchedDevices(json: String) {
        bcStep("device_selected", json.take(80))
        service()?.setTargetFilter(json)
    }

    @JavascriptInterface
    fun restartScan() {
        bcStep("restart_scan")
        service()?.requestScanRecover("page_recover")
    }

    @JavascriptInterface
    fun setRssiMode(mode: String) {
        bcStep("set_rssi_mode", mode.take(16))
        service()?.setRssiMode(mode)
    }

    @JavascriptInterface
    fun setProbeWrites(enabled: String) {
        val on = enabled.equals("true", ignoreCase = true) || enabled == "1"
        service()?.setProbeWrites(on)
    }

    @JavascriptInterface
    fun stopAndUpload() {
        bcStep("stop_and_upload")
        service()?.requestStopRecording()
    }

    @JavascriptInterface
    fun takePhoto() {
        bcStep("take_photo")
        host.onBridgeCommand("takePhoto")
    }

    @JavascriptInterface
    fun breadcrumb(step: String, detail: String) {
        bcStep(step.take(80), detail.take(120))
    }

    @JavascriptInterface
    fun getMicLevel(): String {
        return service()?.micLevel01()?.toString() ?: "0"
    }

    @JavascriptInterface
    fun getMicStatus(): String {
        return service()?.micStatus() ?: "idle"
    }

    @JavascriptInterface
    fun getBleAdsPerSec(): String {
        return AppStatus.snapshot().bleAdsPerSec.toString()
    }

    @JavascriptInterface
    fun getLeAdsSplitPerSec(): String {
        val s = AppStatus.snapshot()
        return "${s.bleAdsPerSecDuringClassic},${s.bleAdsPerSecNotDuringClassic}"
    }

    @JavascriptInterface
    fun setClassicDiscovery(enabled: String) {
        val on = enabled.equals("true", ignoreCase = true) || enabled == "1"
        service()?.setClassicDiscoveryEnabled(on)
    }

    @JavascriptInterface
    fun getClassicDiscovery(): String {
        return if (service()?.classicDiscoveryEnabled() == true) "true" else "false"
    }
}
