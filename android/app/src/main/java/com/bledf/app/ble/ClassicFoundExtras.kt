package com.bledf.app.ble

data class ClassicFoundSnapshot(
    val address: String,
    val name: String?,
    val rssi: Int?,
    val majorClass: Int?,
    val deviceClass: Int?,
    val deviceType: Int,
    val bondState: Int,
)

object ClassicFoundExtras {
    const val RSSI_UNKNOWN: Short = Short.MIN_VALUE

    fun parse(
        address: String,
        rssiShort: Short,
        nameFromDevice: String?,
        nameExtra: String?,
        majorClass: Int?,
        deviceClass: Int?,
        deviceType: Int,
        bondState: Int,
    ): ClassicFoundSnapshot {
        val name = resolveName(nameFromDevice, nameExtra)
        val rssi = if (rssiShort == RSSI_UNKNOWN) null else rssiShort.toInt()
        return ClassicFoundSnapshot(
            address = address,
            name = name,
            rssi = rssi,
            majorClass = majorClass,
            deviceClass = deviceClass,
            deviceType = deviceType,
            bondState = bondState,
        )
    }

    fun resolveName(nameFromDevice: String?, nameExtra: String?): String? {
        val a = nameFromDevice?.trim()?.takeIf { it.isNotEmpty() }
        if (a != null) return a
        val b = nameExtra?.trim()?.takeIf { it.isNotEmpty() }
        return b
    }
}