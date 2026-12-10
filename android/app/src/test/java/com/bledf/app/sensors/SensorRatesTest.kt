package com.bledf.app.sensors

import android.hardware.Sensor
import android.hardware.SensorManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SensorRatesTest {

  @Test
  fun motionAndOrientationSensorsUseFiftyHz() {
    val motionTypes = intArrayOf(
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
        Sensor.TYPE_HEADING,
    )
    for (type in motionTypes) {
      assertEquals(20_000, samplingPeriodUs(type))
      assertNotEquals(SensorManager.SENSOR_DELAY_FASTEST, samplingPeriodUs(type))
    }
  }

  @Test
  fun environmentalSensorsUseFiveHz() {
    assertEquals(200_000, samplingPeriodUs(Sensor.TYPE_LIGHT))
    assertEquals(200_000, samplingPeriodUs(Sensor.TYPE_PRESSURE))
    assertEquals(200_000, samplingPeriodUs(Sensor.TYPE_PROXIMITY))
  }

  @Test
  fun unknownSensorTypeDefaultsToFiveHz() {
    val period = samplingPeriodUs(999_999)
    assertEquals(200_000, period)
    assertNotEquals(SensorManager.SENSOR_DELAY_FASTEST, period)
    assertNotEquals(0, period)
  }
}