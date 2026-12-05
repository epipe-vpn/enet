package net.enet.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WireTest {

    private fun hex(vararg bytes: Int): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }

    private fun ByteArray.hex(): String = joinToString(" ") { "%02X".format(it) }

    @Test
    fun helloEncodesExpectedEnvelope() {
        val actual = Wire.hello("v1", "android", "arm64")
        val expected = hex(
            0x0A, 0x14,
            0x0A, 0x02, 0x76, 0x31,
            0x12, 0x07, 0x61, 0x6E, 0x64, 0x72, 0x6F, 0x69, 0x64,
            0x1A, 0x05, 0x61, 0x72, 0x6D, 0x36, 0x34,
        )
        assertEquals(expected.hex(), actual.hex())
    }

    @Test
    fun resultEncodesExpectedEnvelope() {
        val actual = Wire.result("abc", 123, "")
        val expected = hex(
            0x1A, 0x07,
            0x0A, 0x03, 0x61, 0x62, 0x63,
            0x10, 0x7B,
        )
        assertEquals(expected.hex(), actual.hex())
    }

    @Test
    fun resultEncodesError() {
        val actual = Wire.result("x", 0, "boom")
        val expected = hex(
            0x1A, 0x09,
            0x0A, 0x01, 0x78,
            0x1A, 0x04, 0x62, 0x6F, 0x6F, 0x6D,
        )
        assertEquals(expected.hex(), actual.hex())
    }

    @Test
    fun decodeCheckReadsTargetAndId() {
        // Envelope{ check{ target:"t", id:"i" } }
        val data = hex(0x12, 0x06, 0x0A, 0x01, 0x74, 0x12, 0x01, 0x69)
        val check = Wire.decodeCheck(data)
        assertEquals("t", check?.target)
        assertEquals("i", check?.id)
    }

    @Test
    fun decodeCheckSkipsUnknownFields() {
        // Envelope{ hello{...}, check{ target:"t" } }
        val data = hex(
            0x0A, 0x03, 0x0A, 0x01, 0x61,
            0x12, 0x03, 0x0A, 0x01, 0x74,
        )
        val check = Wire.decodeCheck(data)
        assertEquals("t", check?.target)
        assertEquals("", check?.id)
    }

    @Test
    fun decodeCheckReturnsNullForOtherPayloads() {
        // Envelope{ result{ id:"i" } }
        val data = hex(0x1A, 0x03, 0x0A, 0x01, 0x69)
        assertNull(Wire.decodeCheck(data))
    }

    @Test
    fun decodeCheckHandlesEmptyInput() {
        assertNull(Wire.decodeCheck(ByteArray(0)))
    }
}
