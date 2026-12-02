package dev.mrwick.redline.telemetry

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideLoggerDiscardTest {
    @Test fun shortRealRideIsNotDiscarded() {
        assertFalse(RideLogger.shouldDiscard(everMoved = true, distanceKm = 0, durationMs = 300_000))
    }

    @Test fun neverMovedIsDiscarded() {
        assertTrue(RideLogger.shouldDiscard(everMoved = false, distanceKm = 5, durationMs = 600_000))
    }

    @Test fun keyOnOffBlipIsDiscarded() {
        assertTrue(RideLogger.shouldDiscard(everMoved = true, distanceKm = 0, durationMs = 29_999))
    }
}
