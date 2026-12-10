package com.bledf.app.ble

data class NearbyDeviceRow(
    val address: String,
    val name: String?,
    val rssi: Int?,
    val hasLe: Boolean,
    val hasClassic: Boolean,
    val classLabel: String?,
    val lastSeenMs: Long,
)

object NearbyDeviceMerge {
    const val STALE_MS = 30_000L

    fun merge(
        leRows: List<NearbyDeviceRow>,
        classicRows: List<NearbyDeviceRow>,
        nowMs: Long = System.currentTimeMillis(),
        staleMs: Long = STALE_MS,
    ): List<NearbyDeviceRow> {
        val byAddr = linkedMapOf<String, NearbyDeviceRow>()
        leRows.forEach { row -> byAddr[row.address] = row }
        classicRows.forEach { classic ->
            val prev = byAddr[classic.address]
            byAddr[classic.address] = if (prev == null) classic else combine(prev, classic)
        }
        return byAddr.values
            .filter { !isStale(nowMs, it.lastSeenMs, staleMs) }
            .sortedWith(compareByDescending<NearbyDeviceRow> { sortRssi(it.rssi) }.thenBy { it.address })
    }

    fun combine(le: NearbyDeviceRow, classic: NearbyDeviceRow): NearbyDeviceRow {
        return NearbyDeviceRow(
            address = le.address,
            name = pickName(le.name, classic.name),
            rssi = pickRssi(le.rssi, classic.rssi),
            hasLe = le.hasLe || classic.hasLe,
            hasClassic = le.hasClassic || classic.hasClassic,
            classLabel = classic.classLabel ?: le.classLabel,
            lastSeenMs = maxOf(le.lastSeenMs, classic.lastSeenMs),
        )
    }

    fun pickName(leName: String?, classicName: String?): String? {
        if (!classicName.isNullOrBlank()) return classicName
        return leName?.takeIf { it.isNotBlank() }
    }

    fun isStale(nowMs: Long, lastSeenMs: Long, staleMs: Long = STALE_MS): Boolean {
        return nowMs - lastSeenMs >= staleMs
    }

    private fun pickRssi(le: Int?, classic: Int?): Int? {
        return when {
            le != null && classic != null -> maxOf(le, classic)
            le != null -> le
            else -> classic
        }
    }

    private fun sortRssi(rssi: Int?): Int = rssi ?: Int.MIN_VALUE
}