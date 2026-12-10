package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class PairedExportTest {

    private class MemorySink : TrainingLogSink {
        val lines = mutableListOf<PairedTrainingLine>()
        override fun write(line: PairedTrainingLine) {
            lines.add(line)
        }
    }

    @Test
    fun fixtureFromCoordinatorProvesExportFormatAndPairing() {
        val mac = "AA:BB:CC:DD:EE:FF" // TEST DATA
        val rawHex = "02010611ffaa00cc01"
        val sessionId = "TEST-DATA-SESSION"
        val sink = MemorySink()
        val deviceHolder = TargetDeviceHolder()
        deviceHolder.set(
            TargetDeviceInfo("TEST WATCH", mac, "watch", null, null, null),
        )
        val intervalTracker = AdvertIntervalTracker()
        val pairing = RssiPairingState()
        val coord = TrainingDatasetCoordinator(sink, deviceHolder, intervalTracker, pairing)

        var mono = 1_000_000_000L
        var wall = 1_700_000_000_000L

        fun tickWall() {
            wall += 1L
        }

        fun tickMono(stepNs: Long = 10_000_000L) {
            mono += stepNs
        }

        fun advert(rssi: Int) {
            val interval = coord.intervalMs(mac, mono)
            coord.logTargetAdvert(
                address = mac,
                monoNs = mono,
                wallMs = wall,
                rssi = rssi,
                txPowerScan = -4,
                txPowerLevel = -4,
                rawHex = rawHex,
                intervalMs = interval,
                scanRspMerged = true,
                connectable = true,
                primaryPhy = "1M",
                secondaryPhy = "1M",
                advertisingSid = 0,
                periodicInterval = 0,
            )
            tickWall()
            tickMono(100_000_000L)
        }

        advert(-70)
        advert(-69)
        advert(-68)

        deviceHolder.set(
            TargetDeviceInfo("TEST HEADPHONES", mac, "headphones", 4, 1, 1024),
        )
        coord.logModeChange("passive", "gatt", mono, wall)
        tickWall()
        tickMono()
        coord.logTrainingEvent("gatt_connect_start", mapOf("address" to mac), mono, wall)
        tickWall()
        tickMono()
        coord.setGattConnected(true)
        coord.logTrainingEvent("gatt_connected", mapOf("address" to mac, "status" to 0), mono, wall)
        tickWall()
        tickMono()

        coord.logGattRssi(mac, mono, wall, -62, 0)
        tickWall()
        tickMono(50_000_000L)
        advert(-67)
        tickMono(50_000_000L)
        coord.logGattRssi(mac, mono, wall, -61, 0)
        tickWall()
        tickMono()

        coord.setGattConnected(false)
        coord.logTrainingEvent("gatt_disconnected", mapOf("status" to 19, "address" to mac), mono, wall)

        for (i in 1 until sink.lines.size) {
            assertTrue(sink.lines[i].tMonoNs > sink.lines[i - 1].tMonoNs)
            assertTrue(sink.lines[i].tWallMs > sink.lines[i - 1].tWallMs)
        }

        val adverts = sink.lines.filter { it.type == "advert" }
        val gattRows = sink.lines.filter { it.type == "gatt_rssi" }
        assertEquals(4, adverts.size)
        assertEquals(2, gattRows.size)

        val a1 = adverts[0].payload
        assertEquals(mac, a1["address"])
        assertEquals(-70, a1["rssi"])
        assertEquals(-4, a1["tx_power"])
        assertEquals(-4, a1["tx_power_level"])
        assertEquals(rawHex, a1["raw_hex"])
        assertNull(a1["interval_ms"])
        assertEquals(true, a1["scan_rsp_merged"])
        assertNull(a1["gatt_seq"])
        assertNull(a1["gatt_age_ms"])
        assertNull(a1["gatt_rssi"])

        val a2 = adverts[1].payload
        assertEquals(100L, a2["interval_ms"])

        val a3 = adverts[2].payload
        assertEquals(100L, a3["interval_ms"])

        val g1 = gattRows[0].payload
        assertEquals(-62, g1["rssi"])
        assertEquals(3L, g1["adv_seq"])
        assertEquals(130L, g1["adv_age_ms"])
        assertEquals(-68, g1["adv_rssi"])
        assertEquals(-4, g1["adv_tx_power"])
        assertEquals(rawHex, g1["adv_raw_hex"])

        val a4 = adverts[3].payload
        assertEquals(7L, a4["gatt_seq"])
        assertEquals(50L, a4["gatt_age_ms"])
        assertEquals(-62, a4["gatt_rssi"])
        assertEquals("gatt", adverts[3].rssiMode)

        val jsonBody = sink.lines.joinToString("\n") { PairedRecordCodec.toJsonLine(it) }
        val jsonl = "# TEST DATA — fake MAC $mac\n$jsonBody\n"
        val jsonOut = File("src/test/resources/paired-sample.TEST-DATA.jsonl")
        jsonOut.parentFile?.mkdirs()
        jsonOut.writeText(jsonl)

        val csvBody = buildString {
            append("# TEST DATA — fake MAC ").append(mac).append('\n')
            append(PairedRecordSchema.CSV_HEADER).append('\n')
            sink.lines.forEach { append(PairedRecordSchema.toCsvRow(sessionId, it)).append('\n') }
        }
        val csvOut = File("src/test/resources/paired-sample.TEST-DATA.csv")
        csvOut.writeText(csvBody)

        assertTrue(jsonOut.exists())
        assertTrue(csvOut.exists())
        assertTrue(jsonBody.contains("\"raw_hex\":\"$rawHex\""))
        assertTrue(jsonBody.contains("\"scan_rsp_merged\":true"))
        assertTrue(jsonBody.contains("\"adv_seq\":3"))
        assertTrue(jsonBody.contains("\"device_type\":\"headphones\""))
        assertTrue(jsonBody.contains("\"device_name\":\"TEST HEADPHONES\""))

        val csvG1 = PairedRecordSchema.toCsvRow(sessionId, gattRows[0])
        assertTrue(csvG1.startsWith(sessionId))
        assertTrue(csvG1.contains(",-62,"))
        assertTrue(csvG1.contains(",3,"))
        assertTrue(csvG1.contains(",130,"))
        assertTrue(csvG1.contains(",-68,TEST HEADPHONES,"))

        val csvA4 = PairedRecordSchema.toCsvRow(sessionId, adverts[3])
        assertTrue(csvA4.contains(",-67,-62,"))

        val modeLine = sink.lines.first { it.type == "mode_change" }
        assertEquals("passive", modeLine.payload["from"])
        assertEquals("gatt", modeLine.payload["to"])
        assertEquals("gatt", modeLine.rssiMode)
    }

    @Test
    fun csvRowMapsAdvertAndGattColumns() {
        val device = TargetDeviceInfo(
            "TEST HEADPHONES",
            "AA:BB:CC:DD:EE:FF",
            "headphones",
            4,
            1,
            1024,
        )
        val line = PairedTrainingLine(
            tWallMs = 1L,
            tMonoNs = 2L,
            seq = 3L,
            rssiMode = "gatt",
            type = "gatt_rssi",
            payload = mapOf(
                "address" to "AA:BB:CC:DD:EE:FF",
                "rssi" to -55,
                "adv_seq" to 9L,
                "adv_age_ms" to 40L,
                "adv_tx_power" to -4,
                "adv_raw_hex" to "020106",
                "adv_rssi" to -68,
            ),
            device = device,
        )
        val row = PairedRecordSchema.toCsvRow("S", line)
        assertEquals(
            "S,3,1,2,gatt,gatt_rssi,AA:BB:CC:DD:EE:FF,,-55,,-4,020106,9,40,,,-68,TEST HEADPHONES,AA:BB:CC:DD:EE:FF,headphones,1024",
            row,
        )
        val advertLine = line.copy(
            type = "advert",
            payload = mapOf(
                "address" to "AA:BB:CC:DD:EE:FF",
                "rssi" to -60,
                "gatt_rssi" to -55,
            ),
        )
        assertEquals(
            "S,3,1,2,gatt,advert,AA:BB:CC:DD:EE:FF,-60,-55,,,,,,,,,TEST HEADPHONES,AA:BB:CC:DD:EE:FF,headphones,1024",
            PairedRecordSchema.toCsvRow("S", advertLine),
        )
    }

    @Test
    fun sigWriteProbeAllows18xxOnly() {
        val ok = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val bad = UUID.fromString("12345678-1234-1234-1234-123456789abc")
        assertTrue(BluetoothSigWriteProbe.isAllowedService(ok))
        assertFalse(BluetoothSigWriteProbe.isAllowedService(bad))
    }
}