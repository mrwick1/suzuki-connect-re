package dev.mrwick.redline.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RideLoggerDiscardTest {
    private val start = 1_000_000L

    @Test fun normalDisconnectMeasuresFromRideStart() {
        // Ride ran 5 min; last sample 2 s before disconnect.
        val now = start + 300_000
        val d = RideLogger.rideDurationMs(start, now - 2_000, now, endedByWatchdog = false)
        assertEquals(300_000L, d)
    }

    @Test fun shortRealRideIsNotDiscarded() {
        val now = start + 300_000
        val d = RideLogger.rideDurationMs(start, now - 2_000, now, endedByWatchdog = false)
        assertFalse(RideLogger.shouldDiscard(everMoved = true, distanceKm = 0, durationMs = d))
    }

    @Test fun watchdogEndsAtLastSample() {
        val last = start + 120_000
        val now = last + 11 * 60_000
        assertEquals(last, RideLogger.rideEndMillis(last, now, endedByWatchdog = true))
        assertEquals(now, RideLogger.rideEndMillis(last, now, endedByWatchdog = false))
        assertEquals(120_000L, RideLogger.rideDurationMs(start, last, now, endedByWatchdog = true))
    }
}
