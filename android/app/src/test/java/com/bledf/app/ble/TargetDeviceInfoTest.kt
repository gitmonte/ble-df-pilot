package com.bledf.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetDeviceInfoTest {

    @Test
    fun envelopeAndCsvDeviceColumns() {
        val info = TargetDeviceInfo(
            name = "TEST HEADPHONES",
            address = "AA:BB:CC:DD:EE:FF",
            type = "Headphones",
            deviceClassMajor = 4,
            deviceClassMinor = 1,
            deviceClass = 1024,
        )
        val env = info.envelopeFields()
        assertEquals("TEST HEADPHONES", env["device_name"])
        assertEquals("AA:BB:CC:DD:EE:FF", env["device_address"])
        assertEquals("headphones", env["device_type"])
        assertEquals(4, env["device_class_major"])
        val line = PairedTrainingLine(
            tWallMs = 1L,
            tMonoNs = 2L,
            seq = 3L,
            rssiMode = "passive",
            type = "advert",
            payload = mapOf("rssi" to -70),
            device = info,
        )
        val json = PairedRecordCodec.toJsonLine(line)
        assertTrue(json.contains("\"device_type\":\"headphones\""))
        val csv = PairedRecordSchema.toCsvRow("S", line)
        assertTrue(csv.endsWith("TEST HEADPHONES,AA:BB:CC:DD:EE:FF,headphones,1024"))
        assertTrue(PairedRecordSchema.CSV_HEADER.endsWith("device_class"))
    }
}