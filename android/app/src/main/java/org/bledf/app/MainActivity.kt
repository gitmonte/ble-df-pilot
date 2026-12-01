package org.bledf.app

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
import android.os.IBinder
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.bledf.app.bridge.NativeJsBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var statusStrip: TextView
    private lateinit var webView: WebView
    private var photoButton: Button? = null
    private var stopUploadButton: Button? = null
    private var sessionsButton: Button? = null
    private var service: CollectorService? = null
    private var bound = false
    private var pageLoaded = false
    private var pendingPhoto: File? = null

    private val statusListener = AppStatus.Listener { snap ->
        runOnUiThread { statusStrip.text = AppStatus.format(snap) }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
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
            service?.setPageSink { kind, records -> pushToPage(kind, records) }
            service?.onActivityResumed()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service?.setPageSink(null)
            service = null
            bound = false
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        statusStrip = findViewById(R.id.statusStrip)
        webView = findViewById(R.id.webView)
        photoButton = findViewById(R.id.btnTakePhoto)
        photoButton?.setOnClickListener { launchTakePhoto() }
        stopUploadButton = findViewById(R.id.btnStopUpload)
        stopUploadButton?.setOnClickListener { requestStopAndUpload() }
        sessionsButton = findViewById(R.id.btnSessions)
        sessionsButton?.setOnClickListener {
            startActivity(android.content.Intent(this, SessionListActivity::class.java))
        }
        configureWebView()
        AppStatus.addListener(statusListener)
        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
            pageLoaded = true
        }
        requestNeededPermissions()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        service?.onActivityResumed()
    }

    override fun onPause() {
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        AppStatus.removeListener(statusListener)
        service?.setPageSink(null)
        if (bound) {
            unbindService(connection)
            bound = false
        }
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

    private fun requestStopAndUpload() {
        val svc = service
        if (svc == null) {
            startCollectorIfReady()
            statusStrip.postDelayed({
                service?.requestStopAndUpload()
            }, 300)
            return
        }
        svc.requestStopAndUpload()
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
        val allowed = Uri.parse(BuildConfig.BLE_DF_SERVER_URL)
        return uri.scheme == allowed.scheme && uri.host == allowed.host
    }

    private fun pushToPage(kind: String, records: List<JSONObject>) {
        if (records.isEmpty()) return
        val arr = JSONArray()
        records.forEach { arr.put(it) }
        val fn = when (kind) {
            "ble" -> "nativeBle"
            "sensors" -> "nativeSensors"
            else -> "nativeEvent"
        }
        val js = """
            (function(){
              try {
                var recs = $arr;
                var fn = window.$fn;
                for (var i = 0; i < recs.length; i++) {
                  if (typeof fn === "function") fn(recs[i]);
                  window.dispatchEvent(new CustomEvent("$fn", {detail: recs[i]}));
                }
              } catch (e) {}
            })();
        """.trimIndent()
        webView.post { webView.evaluateJavascript(js, null) }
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
