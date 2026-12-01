package org.bledf.app


import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class BleDfApp : Application() {
    override fun onCreate() {
        super.onCreate()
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
        val PAGE_URL: String = BuildConfig.BLE_DF_SERVER_URL
    }
}
