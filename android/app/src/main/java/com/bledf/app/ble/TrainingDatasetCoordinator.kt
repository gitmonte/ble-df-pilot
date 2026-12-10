package com.bledf.app.ble

import android.os.SystemClock
import com.bledf.app.crash.bcStep
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class TrainingDatasetCoordinator(
    private val logger: TrainingLogSink,
    private val deviceHolder: TargetDeviceHolder = TargetDeviceHolder(),
    private val intervalTracker: AdvertIntervalTracker = AdvertIntervalTracker(),
    private val pairing: RssiPairingState = RssiPairingState(),
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val monoClockNs: () -> Long = { SystemClock.elapsedRealtimeNanos() },
) {
    fun targetDeviceHolder(): TargetDeviceHolder = deviceHolder
    private val seq = AtomicLong(0L)
    private val rssiMode = AtomicReference("passive")
    @Volatile
    var gattConnected: Boolean = false
        private set

    fun setRssiMode(mode: String) {
        rssiMode.set(mode)
    }

    fun currentRssiMode(): String = rssiMode.get()

    fun setGattConnected(connected: Boolean) {
        gattConnected = connected
        if (!connected) pairing.reset()
    }

    fun logModeChange(from: String, to: String, monoNs: Long? = null, wallMs: Long? = null) {
        rssiMode.set(to)
        val payload = mapOf("from" to from, "to" to to)
        emit("mode_change", payload, null, monoNs, wallMs)
        bcStep("rssi_mode", "$from->$to")
    }

    fun logTargetAdvert(
        address: String,
        monoNs: Long,
        wallMs: Long,
        rssi: Int,
        txPowerScan: Any,
        txPowerLevel: Int?,
        rawHex: String?,
        intervalMs: Long?,
        scanRspMerged: Boolean,
        connectable: Boolean,
        primaryPhy: String,
        secondaryPhy: String,
        advertisingSid: Int,
        periodicInterval: Int,
    ): PairedTrainingLine {
        val seqN = seq.incrementAndGet()
        pairing.noteAdvert(seqN, monoNs, rssi, txPowerLevel, rawHex)
        val gattPair = pairing.pairForAdvert(monoNs, gattConnected)
        val payload = linkedMapOf<String, Any?>(
            "address" to address,
            "rssi" to rssi,
            "tx_power" to txPowerScan,
            "tx_power_level" to txPowerLevel,
            "raw_hex" to rawHex,
            "interval_ms" to intervalMs,
            "scan_rsp_merged" to scanRspMerged,
            "connectable" to connectable,
            "primary_phy" to primaryPhy,
            "secondary_phy" to secondaryPhy,
            "advertising_sid" to advertisingSid,
            "periodic_interval" to periodicInterval,
            "gatt_seq" to gattPair.gattSeq,
            "gatt_age_ms" to gattPair.gattAgeMs,
            "gatt_rssi" to gattPair.gattRssi,
        )
        return emit("advert", payload, seqN, monoNs, wallMs)
    }

    fun logGattRssi(address: String, monoNs: Long, wallMs: Long, rssi: Int, status: Int): PairedTrainingLine {
        val seqN = seq.incrementAndGet()
        pairing.noteGatt(seqN, monoNs, rssi)
        val advPair = pairing.pairForGatt(monoNs)
        val payload = linkedMapOf<String, Any?>(
            "address" to address,
            "rssi" to rssi,
            "status" to status,
            "adv_seq" to advPair.advSeq,
            "adv_age_ms" to advPair.advAgeMs,
            "adv_rssi" to advPair.advRssi,
            "adv_tx_power" to advPair.advTxPower,
            "adv_raw_hex" to advPair.advRawHex,
        )
        return emit("gatt_rssi", payload, seqN, monoNs, wallMs)
    }

    fun envelopeForPage(line: PairedTrainingLine): JSONObject {
        return envelopeJson(line)
    }

    fun logTrainingEvent(type: String, payload: JSONObject = JSONObject()) {
        logTrainingEvent(type, jsonObjectToMap(payload))
    }

    fun logTrainingEvent(
        type: String,
        payload: Map<String, Any?>,
        monoNs: Long? = null,
        wallMs: Long? = null,
    ) {
        emit(type, payload, null, monoNs, wallMs)
    }

    fun intervalMs(address: String, monoNs: Long): Long? = intervalTracker.intervalMsFor(address, monoNs)

    private fun emit(
        type: String,
        payload: Map<String, Any?>,
        seqOverride: Long?,
        monoNs: Long?,
        wallOverride: Long? = null,
    ): PairedTrainingLine {
        val wall = wallOverride ?: wallClockMs()
        val mono = monoNs ?: monoClockNs()
        val seqN = seqOverride ?: seq.incrementAndGet()
        val line = PairedTrainingLine(
            tWallMs = wall,
            tMonoNs = mono,
            seq = seqN,
            rssiMode = rssiMode.get(),
            type = type,
            payload = payload,
            device = deviceHolder.get(),
        )
        logger.write(line)
        return line
    }

    private fun envelopeJson(line: PairedTrainingLine): JSONObject {
        return JSONObject()
            .put("ts_wall_ms", line.tWallMs)
            .put("t_mono_ns", line.tMonoNs)
            .put("seq", line.seq)
            .put("rssi_mode", line.rssiMode)
            .put("record_type", line.type)
            .put("payload", mapToJSONObject(line.payload))
    }
}