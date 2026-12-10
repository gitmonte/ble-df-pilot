package com.bledf.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.bledf.app.bridge.NativeJsBridge
import com.bledf.app.crash.StepTraceFile
import com.bledf.app.crash.bcAction
import com.bledf.app.crash.bcStep
import com.bledf.app.util.MainStallWatchdog
import com.bledf.app.util.PageJsBuilder
import com.bledf.app.util.SystemBarInsets
import com.bledf.app.util.shouldStopServiceOnDestroy
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_STOP_RECORDING = "stop_recording"
    }

    private lateinit var statusStrip: TextView
    private lateinit var webView: WebView
    private var photoButton: Button? = null
    private var startStopButton: Button? = null
    private var closeButton: Button? = null
    private var sessionsButton: Button? = null
    private var service: CollectorService? = null
    private var bound = false
    private var pageLoaded = false
    private var pendingPhoto: File? = null
    private val pageJsExecutor = Executors.newSingleThreadExecutor()
    private val stallWatchdog = MainStallWatchdog(
        Handler(Looper.getMainLooper()),
        onStallMs = { stallMs ->
            bcStep("main_stall", stallMs.toString())
            StepTraceFile.flushAndSync()
        },
    )

    private val statusListener = AppStatus.Listener { snap ->
        runOnUiThread {
            statusStrip.text = AppStatus.format(snap)
            refreshRecordingButtons(snap)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        bcStep("permissions_result", result.filter { !it.value }.keys.joinToString(",").take(120))
        startCollectorIfReady()
        service?.onPermissionsGranted()
    }

    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        startCollectorIfReady()
        service?.onPermissionsGranted()
    }

    private val takePicture = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingPhoto
        pendingPhoto = null
        if (file != null) service?.onPhotoCaptured(file, success)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as CollectorService.LocalBinder).service()
            bound = true
            bcStep("service_bound")
            service?.setPageSink { kind, records -> pushToPage(kind, records) }
            service?.setCloseUiSink { runOnUiThread { finishAndRemoveTask() } }
            service?.onActivityResumed()
            refreshRecordingButtons(AppStatus.snapshot())
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bcStep("service_unbound")
            service?.setPageSink(null)
            service?.setCloseUiSink(null)
            service = null
            bound = false
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bcStep("activity_create")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        SystemBarInsets.applyTo(findViewById(R.id.rootLayout))
        statusStrip = findViewById(R.id.statusStrip)
        webView = findViewById(R.id.webView)
        photoButton = findViewById(R.id.btnTakePhoto)
        photoButton?.setOnClickListener { bcAction("tap photo"); launchTakePhoto() }
        startStopButton = findViewById(R.id.btnStartStop)
        startStopButton?.setOnClickListener { toggleRecording() }
        closeButton = findViewById(R.id.btnClose)
        closeButton?.setOnClickListener { requestClose() }
        sessionsButton = findViewById(R.id.btnSessions)
        sessionsButton?.setOnClickListener {
            bcAction("tap sessions")
            startActivity(android.content.Intent(this, SessionListActivity::class.java))
        }
        configureWebView()
        AppStatus.addListener(statusListener)
        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
            pageLoaded = true
        }
        requestNeededPermissions()
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    bcStep("back_pressed")
                    requestClose()
                }
            }
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        bcStep("activity_resume")
        webView.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        service?.onActivityResumed()
        stallWatchdog.start()
        if (intent?.getBooleanExtra(EXTRA_STOP_RECORDING, false) == true) {
            intent?.removeExtra(EXTRA_STOP_RECORDING)
            service?.requestStopRecording()
        }
        refreshRecordingButtons(AppStatus.snapshot())
    }

    override fun onPause() {
        stallWatchdog.stop()
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        bcStep("activity_destroy")
        AppStatus.removeListener(statusListener)
        service?.setPageSink(null)
        service?.setCloseUiSink(null)
        if (bound) {
            unbindService(connection)
            bound = false
        }
        if (shouldStopServiceOnDestroy(isFinishing, isChangingConfigurations)) {
            stopService(Intent(this, CollectorService::class.java))
        }
        pageJsExecutor.shutdown()
        webView.destroy()
        super.onDestroy()
    }

    private fun requestNeededPermissions() {
        val missing = neededPermissions().filter { !granted(it) }
        if (missing.isEmpty()) {
            startCollectorIfReady()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startCollectorIfReady() {
        maybeAskToEnableBluetooth()
        val intent = Intent(this, CollectorService::class.java)
        ContextCompat.startForegroundService(this, intent)
        if (!bound) {
            bindService(intent, connection, BIND_AUTO_CREATE)
        }
        if (!pageLoaded) {
            webView.loadUrl(BleDfApp.PAGE_URL)
            pageLoaded = true
        }
    }

    private fun maybeAskToEnableBluetooth() {
        if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) return
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        if (!adapter.isEnabled) {
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }
    }

    private fun toggleRecording() {
        val svc = service
        if (svc == null) {
            startCollectorIfReady()
            statusStrip.postDelayed({ toggleRecording() }, 300)
            return
        }
        if (svc.isRecording()) {
            bcAction("tap stop")
            invokeBleDfPage("stopFromNativeBar")
            svc.requestStopRecording()
        } else {
            bcAction("tap start")
            svc.requestStartRecording(null) { nativeId ->
                if (!nativeId.isNullOrBlank()) {
                    invokeBleDfPage("startFromNativeBar", nativeId)
                }
            }
        }
    }

    private fun requestClose() {
        bcAction("tap close")
        val svc = service
        if (svc == null) {
            runCatching { stopService(Intent(this, CollectorService::class.java)) }
            finishAndRemoveTask()
            return
        }
        svc.requestClose(fromUser = true)
    }

    private fun refreshRecordingButtons(snap: AppStatus.Snapshot? = null) {
        val recording = snap?.recordingActive ?: service?.isRecording() == true
        startStopButton?.text = getString(if (recording) R.string.stop_recording else R.string.start_recording)
        photoButton?.isEnabled = recording
    }

    private fun invokeBleDfPage(method: String, arg: String? = null) {
        val argJs = if (arg == null) "" else JSONObject.quote(arg)
        val call = if (arg == null) {
            "BleDfPage.$method()"
        } else {
            "BleDfPage.$method($argJs)"
        }
        val js = "(function(){if(window.BleDfPage&&BleDfPage.$method)$call;})();"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    private fun launchTakePhoto() {
        val svc = service
        if (svc == null) {
            startCollectorIfReady()
            statusStrip.postDelayed({
                if (service != null) launchTakePhoto()
            }, 300)
            return
        }
        val file = svc.createPhotoFile()
        if (file == null) {
            return
        }
        pendingPhoto = file
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        takePicture.launch(uri)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        WebView.setWebContentsDebuggingEnabled(true)
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setGeolocationEnabled(true)
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        val bridge = NativeJsBridge(
            { service },
            NativeJsBridge.Host { command ->
                if (command == "takePhoto") runOnUiThread { launchTakePhoto() }
            }
        )
        webView.addJavascriptInterface(bridge, "AndroidBleDf")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                return !isAllowedNav(request.url)
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                val allow = granted(Manifest.permission.ACCESS_FINE_LOCATION)
                callback?.invoke(origin, allow, false)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val allow = ArrayList<String>()
                request.resources.forEach { resource ->
                    when (resource) {
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                            if (granted(Manifest.permission.RECORD_AUDIO)) allow.add(resource)
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                            if (granted(Manifest.permission.CAMERA)) allow.add(resource)
                        PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> allow.add(resource)
                    }
                }
                if (allow.isEmpty()) request.deny() else request.grant(allow.toTypedArray())
            }
        }
    }

    private fun isAllowedNav(uri: Uri): Boolean {
        if (uri.scheme == "http" && uri.host == "10.8.0.1") return true
        return false
    }

    private fun pushToPage(kind: String, records: List<JSONObject>) {
        if (records.isEmpty()) return
        pageJsExecutor.execute {
            val js = PageJsBuilder.build(kind, records)
            if (js.isEmpty()) return@execute
            webView.post { webView.evaluateJavascript(js, null) }
        }
    }

    private fun neededPermissions(): List<String> {
        val list = ArrayList<String>()
        list.add(Manifest.permission.BLUETOOTH_SCAN)
        list.add(Manifest.permission.BLUETOOTH_CONNECT)
        list.add(Manifest.permission.ACCESS_FINE_LOCATION)
        list.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) {
            list.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        list.add(Manifest.permission.RECORD_AUDIO)
        list.add(Manifest.permission.CAMERA)
        return list
    }

    private fun granted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }
}