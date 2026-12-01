package org.bledf.app.bridge

import android.webkit.JavascriptInterface
import org.bledf.app.CollectorService

class NativeJsBridge(
    private val service: () -> CollectorService?,
    private val host: Host
) {

    fun interface Host {
        fun onBridgeCommand(command: String)
    }

    @JavascriptInterface
    fun sessionStarted(sessionId: String) {
        service()?.onPageSessionStarted(sessionId)
    }

    @JavascriptInterface
    fun sessionStopped(sessionId: String) {
        service()?.onPageSessionStopped(sessionId)
    }

    @JavascriptInterface
    fun setTarget(filter: String) {
        service()?.setTargetFilter(filter)
    }

    @JavascriptInterface
    fun watchedDevices(json: String) {
        service()?.setTargetFilter(json)
    }

    @JavascriptInterface
    fun restartScan() {
        service()?.requestScanRecover("page_recover")
    }

    @JavascriptInterface
    fun stopAndUpload() {
        service()?.requestStopAndUpload()
    }

    @JavascriptInterface
    fun takePhoto() {
        host.onBridgeCommand("takePhoto")
    }

    @JavascriptInterface
    fun getMicLevel(): String {
        return service()?.micLevel01()?.toString() ?: "0"
    }

    @JavascriptInterface
    fun getMicStatus(): String {
        return service()?.micStatus() ?: "idle"
    }
}
