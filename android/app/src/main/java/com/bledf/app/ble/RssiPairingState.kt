package com.bledf.app.ble

/**
 * Pure pairing between target adverts and GATT RSSI samples (no Android deps).
 */
class RssiPairingState {

    data class AdvertSnap(
        val seq: Long,
        val monoNs: Long,
        val rssi: Int,
        val txPower: Int?,
        val rawHex: String?,
    )

    data class GattSnap(
        val seq: Long,
        val monoNs: Long,
        val rssi: Int,
    )

    data class GattPairFields(
        val advSeq: Long?,
        val advAgeMs: Long?,
        val advRssi: Int?,
        val advTxPower: Int?,
        val advRawHex: String?,
    )

    data class AdvPairFields(
        val gattSeq: Long?,
        val gattAgeMs: Long?,
        val gattRssi: Int?,
    )

    private var lastAdvert: AdvertSnap? = null
    private var lastGatt: GattSnap? = null

    fun noteAdvert(seq: Long, monoNs: Long, rssi: Int, txPower: Int?, rawHex: String?) {
        lastAdvert = AdvertSnap(seq, monoNs, rssi, txPower, rawHex)
    }

    fun noteGatt(seq: Long, monoNs: Long, rssi: Int) {
        lastGatt = GattSnap(seq, monoNs, rssi)
    }

    fun pairForGatt(monoNs: Long): GattPairFields {
        val adv = lastAdvert
        if (adv == null || adv.monoNs > monoNs) {
            return GattPairFields(null, null, null, null, null)
        }
        val ageMs = (monoNs - adv.monoNs) / 1_000_000L
        return GattPairFields(adv.seq, ageMs, adv.rssi, adv.txPower, adv.rawHex)
    }

    fun pairForAdvert(monoNs: Long, gattConnected: Boolean): AdvPairFields {
        if (!gattConnected) return AdvPairFields(null, null, null)
        val g = lastGatt ?: return AdvPairFields(null, null, null)
        if (g.monoNs > monoNs) return AdvPairFields(null, null, null)
        val ageMs = (monoNs - g.monoNs) / 1_000_000L
        return AdvPairFields(g.seq, ageMs, g.rssi)
    }

    fun reset() {
        lastAdvert = null
        lastGatt = null
    }
}