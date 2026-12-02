package dev.mrwick.redline.ble.bridge

import dev.mrwick.redline.ble.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure-function tests for the logic extracted from BikeBridgeService. */
class BridgePureLogicTest {

    @Test
    fun `clock only when no optional slot is wanted`() {
        for (tick in listOf(0, 4, 5, 99)) {
            assertEquals(IdleSlot.CLOCK, chooseIdleSlot(tick, wantNowPlaying = false, wantRange = false))
        }
    }

    @Test
    fun `all three slots rotate every CYCLE_SECONDS`() {
        val expected = listOf(IdleSlot.CLOCK, IdleSlot.NOW_PLAYING, IdleSlot.RANGE)
        for (tick in 0 until 45) {
            assertEquals(
                "tick $tick",
                expected[(tick / CYCLE_SECONDS) % 3],
                chooseIdleSlot(tick, wantNowPlaying = true, wantRange = true),
            )
        }
        assertEquals(IdleSlot.CLOCK, chooseIdleSlot(4, true, true))
        assertEquals(IdleSlot.NOW_PLAYING, chooseIdleSlot(5, true, true))
        assertEquals(IdleSlot.RANGE, chooseIdleSlot(10, true, true))
        assertEquals(IdleSlot.CLOCK, chooseIdleSlot(15, true, true))
    }

    @Test
    fun `optional slots collapse out`() {
        assertEquals(IdleSlot.RANGE, chooseIdleSlot(5, wantNowPlaying = false, wantRange = true))
        assertEquals(IdleSlot.CLOCK, chooseIdleSlot(10, wantNowPlaying = false, wantRange = true))
        assertEquals(IdleSlot.NOW_PLAYING, chooseIdleSlot(5, wantNowPlaying = true, wantRange = false))
    }

    @Test
    fun `tempFromByte zero means unknown and otherwise decodes to celsius`() {
        assertNull(tempFromByte(0))
        // byte = 115 + fahrenheit; 32 F = 0 C -> byte 147; 212 F = 100 C -> byte 327
        assertEquals(0.0, tempFromByte(147)!!, 1e-9)
        assertEquals(100.0, tempFromByte(327)!!, 1e-9)
    }

    @Test
    fun `notification title and text per state`() {
        assertEquals("Connecting to bike…", notificationTitle(ConnectionState.Idle))
        assertEquals("Connecting to bike…", notificationTitle(ConnectionState.Connecting))
        assertEquals("Connecting to bike…", notificationTitle(ConnectionState.Discovering))
        assertEquals("Bike connected", notificationTitle(ConnectionState.Ready))
        assertEquals("Disconnected — auto-reconnecting", notificationTitle(ConnectionState.Disconnected(8)))
        assertEquals("Connection failed", notificationTitle(ConnectionState.Failed("x")))

        assertEquals("Tap to view dashboard", notificationText(ConnectionState.Ready))
        assertEquals("boom", notificationText(ConnectionState.Failed("boom")))
        assertEquals("", notificationText(ConnectionState.Idle))
        assertEquals("", notificationText(ConnectionState.Disconnected(8)))
    }
}
