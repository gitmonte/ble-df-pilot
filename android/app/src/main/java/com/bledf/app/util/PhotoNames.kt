package com.bledf.app.util

import java.util.Calendar
import java.util.TimeZone

object PhotoNames {
    private val SAFE = Regex("^photo-[A-Za-z0-9._\\-]{1,120}\\.jpe?g$")

    fun newJpegName(): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        val stamp = String.format(
            "%04d%02d%02d-%02d%02d%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            cal.get(Calendar.SECOND)
        )
        return "photo-$stamp-${SessionIds.randomToken(6)}.jpg"
    }

    fun isSafeJpegName(name: String): Boolean = SAFE.matches(name)

    fun uploadFieldName(filename: String): String = "photo__$filename"
}
