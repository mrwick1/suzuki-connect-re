package dev.mrwick.redline.location

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/** Pure-JVM tests for [TrackFilter]: accuracy gate and jump-speed gate. */
class TrackFilterTest {

    private val lat0 = 12.0
    private val lng0 = 76.0

    /** Latitude offset in degrees for [m] metres north. */
    private fun north(m: Double) = m / 6_371_008.8 * 180 / PI

    private fun fix(t: Long, dNorthM: Double = 0.0, accuracy: Float? = 5f) = LocationSample(
        tMillis = t,
        lat = lat0 + north(dNorthM),
        lng = lng0,
        altitudeM = null,
        accuracyM = accuracy,
    )

    @Test fun keepsFixAtAccuracyLimit() {
        assertTrue(TrackFilter().accept(fix(0, accuracy = 30f)))
    }

    @Test fun dropsFixOverAccuracyLimit() {
        assertFalse(TrackFilter().accept(fix(0, accuracy = 30.1f)))
    }

    @Test fun keepsFixWithUnknownAccuracy() {
        assertTrue(TrackFilter().accept(fix(0, accuracy = null)))
    }

    @Test fun dropsSecondFixThatJumpsAbove250KmhAndKeepsItsReference() {
        val f = TrackFilter()
        assertTrue(f.accept(fix(0)))
        // 1 km in 10 s = 360 km/h: a jump.
        assertFalse(f.accept(fix(10_000, dNorthM = 1_000.0)))
        // Near the first fix: 10 m in 10 s is kept. The rejected fix was not the reference.
        assertTrue(f.accept(fix(10_000, dNorthM = 10.0)))
    }

    @Test fun keepsSecondFixAt180KmhWithinLimit() {
        val f = TrackFilter()
        assertTrue(f.accept(fix(0)))
        // 1 km in 20 s = 180 km/h.
        assertTrue(f.accept(fix(20_000, dNorthM = 1_000.0)))
    }

    @Test fun dropsFixWithNonAdvancingTimestamp() {
        val f = TrackFilter()
        assertTrue(f.accept(fix(5_000)))
        assertFalse(f.accept(fix(5_000, dNorthM = 1.0)))
        assertFalse(f.accept(fix(4_000, dNorthM = 1.0)))
    }

    @Test fun rejectedAccuracyFixDoesNotBecomeReference() {
        val f = TrackFilter()
        assertTrue(f.accept(fix(0)))
        // Bad fix far away, rejected by accuracy only.
        assertFalse(f.accept(fix(1_000, dNorthM = 5_000.0, accuracy = 80f)))
        // Good fix 10 m away after 10 s is kept, so the bad fix was not the reference.
        assertTrue(f.accept(fix(10_000, dNorthM = 10.0)))
    }

    @Test fun badFirstFixIsReplacedAfterRepeatedJumps() {
        val f = TrackFilter()
        // Bad first fix 5 km off. Real fixes then move 10 m every 10 s but all look like jumps from it.
        assertTrue(f.accept(fix(0, dNorthM = 5_000.0)))
        repeat(TrackFilter.MAX_REJECTED_JUMPS) { assertFalse(f.accept(fix(10_000L * (it + 1), dNorthM = 10.0 * it))) }
        val t = 10_000L * (TrackFilter.MAX_REJECTED_JUMPS + 1)
        assertTrue(f.accept(fix(t, dNorthM = 10.0 * TrackFilter.MAX_REJECTED_JUMPS)))
        // The new reference holds: the next real fix is kept.
        assertTrue(f.accept(fix(t + 10_000, dNorthM = 10.0 * (TrackFilter.MAX_REJECTED_JUMPS + 1))))
    }
}
