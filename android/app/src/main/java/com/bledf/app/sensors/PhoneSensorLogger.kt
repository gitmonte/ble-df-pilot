package com.bledf.app.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.bledf.app.log.SessionLogger
import org.json.JSONArray
import org.json.JSONObject

class PhoneSensorLogger(
    private val context: Context,
    private val logger: SessionLogger,
    private val onSensorForPage: (JSONObject) -> Unit
) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val lastWriteNs = HashMap<String, Long>()
    private val listeners = ArrayList<Sensor>()
    @Volatile
    private var started = false
    @Volatile
    var sessionLogging = false
    private var sensorThread: HandlerThread? = null
    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    fun start() {
        if (started) return
        started = true
        val thread = HandlerThread("bledf-sensors").apply { start() }
        sensorThread = thread
        val sensorHandler = Handler(thread.looper)
        val all = manager.getSensorList(Sensor.TYPE_ALL)
        val inventory = JSONArray()
        all.forEach { sensor ->
            val skip = shouldSkip(sensor)
            inventory.put(sensorJson(sensor).put("skipped", skip))
            if (!skip) {
                val periodUs = samplingPeriodUs(sensor.type)
                val ok = manager.registerListener(this, sensor, periodUs, sensorHandler)
                if (ok) listeners.add(sensor)
            }
        }
        if (sessionLogging) logger.write(
            "event",
            JSONObject()
                .put("text", "sensor_inventory")
                .put("count", all.size)
                .put("registered", listeners.size)
                .put("sensors", inventory)
        )
    }

    fun stop() {
        if (!started) return
        started = false
        manager.unregisterListener(this)
        listeners.clear()
        lastWriteNs.clear()
        sensorThread?.quitSafely()
        sensorThread = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        val sensor = event.sensor ?: return
        val key = sensorKey(sensor)
        if (shouldDownsample(sensor) && !mayWrite(key, event.timestamp)) return
        val values = JSONArray()
        event.values.forEach { values.put(it.toDouble()) }
        val payload = JSONObject()
            .put("type", typeName(sensor))
            .put("sensor_name", sensor.name)
            .put("sensor_type", sensor.type)
            .put("vendor", sensor.vendor)
            .put("values", values)
            .put("accuracy", event.accuracy)
            .put("event_timestamp_ns", event.timestamp)
            .put("wakeup", sensor.isWakeUpSensor)
            .put("source", "native")
        if (sessionLogging) logger.write("sensor", payload)
        maybeUpdateOrientation(sensor, event)
        if (isBridgeType(sensor.type)) {
            onSensorForPage(JSONObject().put("payload", payload))
        }
    }

    private fun maybeUpdateOrientation(sensor: Sensor, event: SensorEvent) {
        val type = sensor.type
        val isRotation = type == Sensor.TYPE_ROTATION_VECTOR ||
            type == Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR
        val isHeading = Build.VERSION.SDK_INT >= 33 && type == Sensor.TYPE_HEADING
        if (!isRotation && !isHeading) return
        val displayRotation = try {
            if (Build.VERSION.SDK_INT >= 30) context.display?.rotation else null
        } catch (_: Exception) {
            null
        }
        if (isHeading) {
            val heading = event.values.firstOrNull()?.toDouble()
            val current = LatestOrientation.get()
            LatestOrientation.set(
                headingDeg = heading,
                azimuthDeg = current.azimuthDeg,
                pitchDeg = current.pitchDeg,
                rollDeg = current.rollDeg,
                uprightHeadingDeg = current.uprightHeadingDeg,
                displayRotation = displayRotation,
                updatedAtMs = System.currentTimeMillis()
            )
            return
        }
        try {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            SensorManager.getOrientation(rotationMatrix, orientation)
            val azimuth = Math.toDegrees(orientation[0].toDouble())
            val pitch = Math.toDegrees(orientation[1].toDouble())
            val roll = Math.toDegrees(orientation[2].toDouble())
            val heading = (azimuth + 360.0) % 360.0
            var upright = heading
            if (SensorManager.remapCoordinateSystem(
                    rotationMatrix,
                    SensorManager.AXIS_X,
                    SensorManager.AXIS_Z,
                    remappedMatrix
                )
            ) {
                SensorManager.getOrientation(remappedMatrix, orientation)
                upright = (Math.toDegrees(orientation[0].toDouble()) + 360.0) % 360.0
            }
            LatestOrientation.set(
                headingDeg = heading,
                azimuthDeg = azimuth,
                pitchDeg = pitch,
                rollDeg = roll,
                uprightHeadingDeg = upright,
                displayRotation = displayRotation ?: Surface.ROTATION_0,
                updatedAtMs = System.currentTimeMillis()
            )
        } catch (_: Exception) {
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor == null) return
        if (sessionLogging) logger.write(
            "event",
            JSONObject()
                .put("text", "sensor_accuracy")
                .put("sensor_name", sensor.name)
                .put("sensor_type", sensor.type)
                .put("accuracy", accuracy)
        )
    }

    private fun mayWrite(key: String, timestampNs: Long): Boolean {
        val last = lastWriteNs[key] ?: 0L
        if (timestampNs - last < MIN_PERIOD_NS) return false
        lastWriteNs[key] = timestampNs
        return true
    }

    private fun shouldDownsample(sensor: Sensor): Boolean {
        return when (sensor.type) {
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_LINEAR_ACCELERATION,
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
            Sensor.TYPE_ORIENTATION,
            Sensor.TYPE_ACCELEROMETER_UNCALIBRATED,
            Sensor.TYPE_GYROSCOPE_UNCALIBRATED,
            Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> true
            else -> sensor.minDelay in 1 until 20_000
        }
    }

    private fun shouldSkip(sensor: Sensor): Boolean {
        val name = (sensor.name ?: "").lowercase()
        val type = typeName(sensor).lowercase()
        val stringType = sensor.stringType?.lowercase() ?: ""
        if (name.contains("camera") || type.contains("camera") || stringType.contains("camera")) return true
        if (name.contains("microphone") || type.contains("microphone") || stringType.contains("mic")) return true
        return when (sensor.reportingMode) {
            Sensor.REPORTING_MODE_ONE_SHOT,
            Sensor.REPORTING_MODE_SPECIAL_TRIGGER -> true
            else -> false
        }
    }

    private fun isBridgeType(type: Int): Boolean {
        return type == Sensor.TYPE_ACCELEROMETER ||
            type == Sensor.TYPE_GYROSCOPE ||
            type == Sensor.TYPE_MAGNETIC_FIELD ||
            type == Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED ||
            type == Sensor.TYPE_GRAVITY ||
            type == Sensor.TYPE_LINEAR_ACCELERATION ||
            type == Sensor.TYPE_ROTATION_VECTOR ||
            type == Sensor.TYPE_GAME_ROTATION_VECTOR ||
            type == Sensor.TYPE_PRESSURE ||
            type == Sensor.TYPE_LIGHT ||
            type == Sensor.TYPE_PROXIMITY
    }

    private fun sensorJson(sensor: Sensor): JSONObject {
        return JSONObject()
            .put("name", sensor.name)
            .put("type", sensor.type)
            .put("type_name", typeName(sensor))
            .put("string_type", sensor.stringType ?: JSONObject.NULL)
            .put("vendor", sensor.vendor)
            .put("version", sensor.version)
            .put("resolution", sensor.resolution.toDouble())
            .put("min_delay_us", sensor.minDelay)
            .put("max_range", sensor.maximumRange.toDouble())
            .put("power_ma", sensor.power.toDouble())
            .put("wakeup", sensor.isWakeUpSensor)
            .put("reporting_mode", sensor.reportingMode)
    }

    private fun sensorKey(sensor: Sensor): String = "${sensor.type}:${sensor.name}:${sensor.isWakeUpSensor}"

    private fun typeName(sensor: Sensor): String {
        return when (sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> "accelerometer"
            Sensor.TYPE_MAGNETIC_FIELD -> "magnetometer"
            Sensor.TYPE_ORIENTATION -> "orientation"
            Sensor.TYPE_GYROSCOPE -> "gyroscope"
            Sensor.TYPE_LIGHT -> "light"
            Sensor.TYPE_PRESSURE -> "barometer"
            Sensor.TYPE_TEMPERATURE -> "temperature"
            Sensor.TYPE_PROXIMITY -> "proximity"
            Sensor.TYPE_GRAVITY -> "gravity"
            Sensor.TYPE_LINEAR_ACCELERATION -> "linear_acceleration"
            Sensor.TYPE_ROTATION_VECTOR -> "rotation_vector"
            Sensor.TYPE_RELATIVE_HUMIDITY -> "relative_humidity"
            Sensor.TYPE_AMBIENT_TEMPERATURE -> "ambient_temperature"
            Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> "magnetometer_uncalibrated"
            Sensor.TYPE_GAME_ROTATION_VECTOR -> "game_rotation_vector"
            Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> "gyroscope_uncalibrated"
            Sensor.TYPE_SIGNIFICANT_MOTION -> "significant_motion"
            Sensor.TYPE_STEP_DETECTOR -> "step_detector"
            Sensor.TYPE_STEP_COUNTER -> "step_counter"
            Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> "geomagnetic_rotation_vector"
            Sensor.TYPE_HEART_RATE -> "heart_rate"
            Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> "accelerometer_uncalibrated"
            Sensor.TYPE_HINGE_ANGLE -> "hinge_angle"
            Sensor.TYPE_HEAD_TRACKER -> "head_tracker"
            Sensor.TYPE_HEADING -> "heading"
            else -> sensor.stringType ?: "type_${sensor.type}"
        }
    }

    companion object {
        private const val MIN_PERIOD_NS = 20_000_000L
    }
}
