package dev.mrwick.redline.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

/** Tests for the a537 [TelemetryFrame] decoder/encoder. */
class TelemetryFrameTest {

    // Real captured a537 from M0: engine off, no nav.
    private val sample = hex("a5373030303031363732393034393131303030393834394e3439ffff267f")

    @Test fun decodeEngineOff() {
        val f = TelemetryFrame.decode(sample)
        assertEquals(0, f.speedKmh)
        assertEquals(16729, f.odometerKm)
        assertEquals(4911.0, f.tripAKm, 1e-9)
        assertEquals(984.9, f.tripBKm, 1e-9)
        assertEquals(0x4E, f.byte23)
        assertEquals(4, f.fuelBars)
        // ...4e 34 39 ff ff 26 7f: byte 24 = 0x34 ('4'), byte 25 = 0x39, bytes 26-27 = FF FF.
        assertEquals(0x39, f.rawByte25)
        assertEquals(57, f.engineTempC)
    }

    @Test fun byte25FfIsNoData() {
        val raw = sample.copyOf()
        raw[25] = 0xFF.toByte()
        raw[28] = checksum(raw).toByte()
        val f = TelemetryFrame.decode(raw)
        assertEquals(255, f.rawByte25)
        assertNull(f.engineTempC)
    }

    @Test fun engineTempNullWhenBytes2627NotFf() {
        val raw = sample.copyOf()
        raw[26] = 0x12
        raw[28] = checksum(raw).toByte()
        val f = TelemetryFrame.decode(raw)
        assertEquals(0x39, f.rawByte25)
        assertNull(f.engineTempC)
        // Decoded frame re-encodes byte-exact, bytes 26-27 included.
        assertArrayEquals(raw, f.encode())
    }

    @Test fun decodeEncodeIsByteExact() {
        assertArrayEquals(sample, TelemetryFrame.decode(sample).encode())
    }

    @Test fun dispatchReturnsTelemetryFrame() {
        val f = decodeFrame(sample)
        assertTrue("expected TelemetryFrame but got ${f::class}", f is TelemetryFrame)
    }

    @Test fun roundtripBasicConstruct() {
        val f = TelemetryFrame(
            speedKmh = 42,
            odometerKm = 16729,
            tripAKm = 123.4,
            tripBKm = 56.7,
            fuelBars = 4,
            rawByte25 = 101,
        )
        val out = f.encode()
        assertEquals(FRAME_LEN, out.size)
        assertTrue("frame must be well-formed", isWellFormed(out))
        val decoded = TelemetryFrame.decode(out)
        assertEquals(42, decoded.speedKmh)
        assertEquals(16729, decoded.odometerKm)
        assertTrue(abs(decoded.tripAKm - 123.4) < 0.001)
        assertTrue(abs(decoded.tripBKm - 56.7) < 0.001)
        assertEquals(4, decoded.fuelBars)
        assertEquals(101, decoded.rawByte25)
        assertEquals(101, decoded.engineTempC)
    }

    @Test fun encodeWritesRawByte25AndFfPadding() {
        val f = TelemetryFrame(
            speedKmh = 0,
            odometerKm = 0,
            tripAKm = 0.0,
            tripBKm = 0.0,
            fuelBars = null,
            rawByte25 = 0x2A,
        )
        val out = f.encode()
        assertEquals(0x00.toByte(), out[24])
        assertEquals(0x2A.toByte(), out[25])
        assertEquals(0xFF.toByte(), out[26])
        assertEquals(0xFF.toByte(), out[27])
    }

    @Test fun rawByte25MustBeAByte() {
        try {
            TelemetryFrame(0, 0, 0.0, 0.0, null, rawByte25 = 256)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
