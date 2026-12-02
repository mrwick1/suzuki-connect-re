package dev.mrwick.redline.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BikeModelTest {
    @Test fun gixxerIsSum() {
        val m = BikeModel.parse("XBM11ABCDEFG")!!
        assertEquals('B', m.family)
        assertEquals("BM11", m.modelCode)
        assertEquals("Gixxer / Gixxer SF", m.model)
        assertEquals(ChecksumMode.SUM, m.checksumMode)
    }

    @Test fun familyAIsInverted() {
        val m = BikeModel.parse("XAS01ABCDEFG")!!
        assertEquals("Access 125", m.model)
        assertEquals(ChecksumMode.INVERTED, m.checksumMode)
    }

    @Test fun familyCIsSum() {
        val m = BikeModel.parse("XCS0xABCDEFG")!!
        assertEquals("Access TFT", m.model)
        assertEquals(ChecksumMode.SUM, m.checksumMode)
    }

    @Test fun unknownCodeKeepsFamilyChecksum() {
        val m = BikeModel.parse("XBZ99ABCDEFG")!!
        assertNull(m.model)
        assertEquals(ChecksumMode.SUM, m.checksumMode)
        assertEquals(ChecksumMode.INVERTED, BikeModel.parse("XAZ99ABCDEFG")!!.checksumMode)
    }

    @Test fun badNames() {
        assertNull(BikeModel.parse("short"))
        assertNull(BikeModel.parse("XDM11ABCDEFG"))
    }

    @Test fun invertedFrameRoundTrip() {
        val f = IdentityFrame(name = "Rider", isFresh = true)
        val bytes = f.encode(ChecksumMode.INVERTED)
        assertEquals((255 - checksum(bytes)) and 0xFF, bytes[28].toInt() and 0xFF)
        assertEquals(f.name, IdentityFrame.decode(bytes, ChecksumMode.INVERTED).name)
    }
}
