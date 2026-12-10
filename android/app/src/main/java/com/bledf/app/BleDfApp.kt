package com.bledf.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.bledf.app.crash.CrashHandler
import com.bledf.app.crash.CrashUploader
import com.bledf.app.crash.StepTraceFile
import com.bledf.app.crash.bcStep

class BleDfApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashHandler.install(this)
        StepTraceFile.install(this)
        bcStep("app_start")
        CrashUploader.startOnLaunch(this)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        channel.setShowBadge(false)
        channel.description = getString(R.string.notification_text)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "collector"
        const val NOTIFICATION_ID = 41
        const val PAGE_URL = "http://10.8.0.1:8080/ble-df-collector/"
    }
}
