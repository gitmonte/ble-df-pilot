package com.bledf.app.ble

/**
 * Tagged training target identity (pure Kotlin).
 */
data class TargetDeviceInfo(
    val name: String?,
    val address: String?,
    val type: String,
    val deviceClassMajor: Int?,
    val deviceClassMinor: Int?,
    val deviceClass: Int?,
) {
    fun isSet(): Boolean = !address.isNullOrBlank() || !name.isNullOrBlank()

    fun normalizedType(): String = when (type.lowercase()) {
        "watch" -> "watch"
        "headphones" -> "headphones"
        else -> "other"
    }

    fun envelopeFields(): Map<String, Any?> = mapOf(
        "device_name" to (name ?: ""),
        "device_address" to (address ?: ""),
        "device_type" to normalizedType(),
        "device_class_major" to deviceClassMajor,
        "device_class_minor" to deviceClassMinor,
        "device_class" to deviceClass,
    )

    fun metadataObject(): Map<String, Any?> = mapOf(
        "name" to (name ?: ""),
        "address" to (address ?: ""),
        "type" to normalizedType(),
        "bluetooth_class" to if (deviceClass == null) {
            null
        } else {
            mapOf(
                "major" to deviceClassMajor,
                "minor" to deviceClassMinor,
                "device_class" to deviceClass,
            )
        },
    )

    companion object {
        fun empty(): TargetDeviceInfo = TargetDeviceInfo(
            name = null,
            address = null,
            type = "other",
            deviceClassMajor = null,
            deviceClassMinor = null,
            deviceClass = null,
        )
    }
}

class TargetDeviceHolder {
    @Volatile
    private var current: TargetDeviceInfo = TargetDeviceInfo.empty()

    fun get(): TargetDeviceInfo = current

    fun set(info: TargetDeviceInfo) {
        current = info.copy(type = info.normalizedType())
    }
}