package org.bledf.app.sensors

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

object LatestOrientation {
    data class Snapshot(
        val headingDeg: Double?,
        val azimuthDeg: Double?,
        val pitchDeg: Double?,
        val rollDeg: Double?,
        val uprightHeadingDeg: Double?,
        val displayRotation: Int?,
        val updatedAtMs: Long
    )

    private val latest = AtomicReference(
        Snapshot(null, null, null, null, null, null, 0L)
    )

    fun set(
        headingDeg: Double?,
        azimuthDeg: Double?,
        pitchDeg: Double?,
        rollDeg: Double?,
        uprightHeadingDeg: Double?,
        displayRotation: Int?,
        updatedAtMs: Long
    ) {
        latest.set(
            Snapshot(
                headingDeg,
                azimuthDeg,
                pitchDeg,
                rollDeg,
                uprightHeadingDeg,
                displayRotation,
                updatedAtMs
            )
        )
    }

    fun get(): Snapshot = latest.get()

    fun toJson(): JSONObject {
        val s = latest.get()
        return JSONObject()
            .put("heading_deg", s.headingDeg ?: JSONObject.NULL)
            .put("azimuth_deg", s.azimuthDeg ?: JSONObject.NULL)
            .put("pitch_deg", s.pitchDeg ?: JSONObject.NULL)
            .put("roll_deg", s.rollDeg ?: JSONObject.NULL)
            .put("upright_heading_deg", s.uprightHeadingDeg ?: JSONObject.NULL)
            .put("display_rotation", s.displayRotation ?: JSONObject.NULL)
            .put("orientation_updated_at_ms", if (s.updatedAtMs == 0L) JSONObject.NULL else s.updatedAtMs)
    }
}
