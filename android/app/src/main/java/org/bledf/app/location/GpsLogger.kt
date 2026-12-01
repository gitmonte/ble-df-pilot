package org.bledf.app.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import org.bledf.app.AppStatus
import org.bledf.app.log.SessionLogger
import org.json.JSONObject

class GpsLogger(
    context: Context,
    private val logger: SessionLogger
) {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    @Volatile
    private var started = false
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handle(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

        override fun onProviderEnabled(provider: String) {
            logger.write("event", JSONObject().put("text", "gps_provider_enabled").put("provider", provider))
        }

        override fun onProviderDisabled(provider: String) {
            logger.write("event", JSONObject().put("text", "gps_provider_disabled").put("provider", provider))
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        started = true
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        var started = 0
        providers.forEach { provider ->
            if (manager.isProviderEnabled(provider) || provider == LocationManager.PASSIVE_PROVIDER) {
                try {
                    manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    started++
                } catch (_: Exception) {
                }
            }
        }
        manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { handle(it) }
            ?: manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)?.let { handle(it) }
        logger.write("event", JSONObject().put("text", "gps_start").put("providers_started", started))
        if (started == 0) {
            AppStatus.setGpsAccuracy(null)
        }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { manager.removeUpdates(listener) }
    }

    private fun handle(location: Location) {
        val acc = if (location.hasAccuracy()) location.accuracy.toDouble() else null
        AppStatus.setGpsAccuracy(acc)
        val payload = JSONObject()
            .put("lat", location.latitude)
            .put("lon", location.longitude)
            .put("accuracy", acc ?: JSONObject.NULL)
            .put("speed", if (location.hasSpeed()) location.speed.toDouble() else JSONObject.NULL)
            .put("bearing", if (location.hasBearing()) location.bearing.toDouble() else JSONObject.NULL)
            .put("altitude", if (location.hasAltitude()) location.altitude else JSONObject.NULL)
            .put("provider", location.provider ?: JSONObject.NULL)
            .put("gpsTimeMs", location.time)
            .put("phoneClockMs", System.currentTimeMillis())
            .put("elapsedRealtimeNs", location.elapsedRealtimeNanos)
            .put("source", "native")
        if (location.hasVerticalAccuracy()) {
            payload.put("verticalAccuracy", location.verticalAccuracyMeters)
        }
        if (location.hasSpeedAccuracy()) {
            payload.put("speedAccuracy", location.speedAccuracyMetersPerSecond)
        }
        if (location.hasBearingAccuracy()) {
            payload.put("bearingAccuracy", location.bearingAccuracyDegrees)
        }
        logger.write("geo", payload)
    }
}
