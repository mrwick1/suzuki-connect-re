package dev.mrwick.redline.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frames from our own app's frame log (2026-06-16) on the real bike. RX = CAP; TX = our encoder's output. */
class CaptureFixturesTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun rxTelemetry() {
        val b = hex("a5 37 30 30 30 30 31 37 36 39 38 30 35 38 38 30 39 30 30 36 38 36 34 4e 32 41 ff ff 3b 7f")
        assertTrue(isWellFormed(b))
        val f = decodeFrame(b) as TelemetryFrame
        assertEquals(0, f.speedKmh)
        assertEquals(17698, f.odometerKm)
        assertEquals(5880.9, f.tripAKm, 0.0)
        assertEquals(686.4, f.tripBKm, 0.0)
        assertEquals(0x41, f.rawTail[2].toInt() and 0xFF)
        assertEquals(0x41, f.rawByte25)
        assertEquals(0x41, f.engineTempC)
        assertArrayEquals(b, f.encode())
        assertArrayEquals(b.copyOfRange(23, 28), f.rawTail)
    }

    @Test fun txHeartbeat() {
        val b = hex("a5 33 33 4e ff ff ff 33 30 39 33 30 32 31 4e 4e ff ff ff ff ff 02 c3 01 ff ff ff ff 6c 7f")
        val f = HeartbeatFrame.decode(b)
        assertArrayEquals(b, f.copy(raw = null).encode())
    }

    @Test fun txIdentity() {
        val b = hex("a5 36 52 69 64 65 72 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 ff ff ff ff ff 46 6d 7f")
        val f = IdentityFrame.decode(b)
        assertEquals("Rider", f.name)
        assertArrayEquals(b, f.copy(raw = null).encode())
    }

    @Test fun txIdleClock() {
        val b = hex("a5 31 2e ff 30 30 30 32 20 30 39 33 31 50 4d ff ff ff 30 30 32 36 43 31 31 ff ff ff 11 7f")
        val f = NavFrame.decode(b)
        assertArrayEquals(b, f.copy(raw = null).encode())
    }
}
