package com.bledf.app.sensors

import android.hardware.Sensor

/** Sampling period (microseconds) for SensorManager.registerListener. */
fun samplingPeriodUs(sensorType: Int): Int {
    return if (isMotionOrOrientation(sensorType)) 20_000 else 200_000
}

private fun isMotionOrOrientation(sensorType: Int): Boolean {
    return when (sensorType) {
        Sensor.TYPE_ACCELEROMETER,
        Sensor.TYPE_ACCELEROMETER_UNCALIBRATED,
        Sensor.TYPE_GYROSCOPE,
        Sensor.TYPE_GYROSCOPE_UNCALIBRATED,
        Sensor.TYPE_MAGNETIC_FIELD,
        Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED,
        Sensor.TYPE_GRAVITY,
        Sensor.TYPE_LINEAR_ACCELERATION,
        Sensor.TYPE_ROTATION_VECTOR,
        Sensor.TYPE_GAME_ROTATION_VECTOR,
        Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
        Sensor.TYPE_ORIENTATION,
        Sensor.TYPE_HEADING -> true
        else -> false
    }
}