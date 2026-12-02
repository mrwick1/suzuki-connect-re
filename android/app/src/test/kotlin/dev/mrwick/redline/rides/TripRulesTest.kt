package dev.mrwick.redline.rides

import dev.mrwick.redline.data.StopKind
import dev.mrwick.redline.rides.TripAction.CloseStop
import dev.mrwick.redline.rides.TripAction.Continue
import dev.mrwick.redline.rides.TripAction.EndRide
import dev.mrwick.redline.rides.TripAction.OpenStop
import dev.mrwick.redline.rides.TripAction.StartRide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scenario table for [TripRules] with a fake clock. Every action is recorded with the time it was returned. */
class TripRulesTest {
    private val sec = 1_000L
    private val min = 60_000L

    private class Sim {
        var now = 1_000_000_000L
        val rules = TripRules { now }
        val log = mutableListOf<Pair<Long, TripAction>>()
        val actions get() = log.map { it.second }

        fun record(a: List<TripAction>) = a.forEach { log += now to it }

        fun advance(ms: Long) { now += ms }

        fun tel(speed: Int, odo: Int = 1000) = record(rules.onTelemetry(speed, odo))
        fun gps(speedMps: Float?, lat: Double, lng: Double = 76.0) = record(rules.onGps(speedMps, lat, lng))
        fun tick() = record(rules.tick())

        /** Ticks every 30 s for [ms]. */
        fun ticksFor(ms: Long) {
            var left = ms
            while (left > 0) {
                val step = minOf(30_000L, left)
                advance(step)
                tick()
                left -= step
            }
        }

        /** Telemetry every 5 s for [ms]. */
        fun telFor(ms: Long, speed: Int, odo: Int = 1000) {
            var left = ms
            while (left > 0) {
                advance(5_000L)
                tel(speed, odo)
                left -= 5_000L
            }
        }

        /** Parked-connect then movement: leaves the rules in RIDING with the last sample at [now]. */
        fun startRiding(odo: Int = 1000) {
            tel(0, odo)
            advance(5_000L)
            tel(40, odo)
        }

        inline fun <reified T : TripAction> all() = actions.filterIsInstance<T>()
    }

    // ── start gating ────────────────────────────────────────────────────────────

    @Test fun parkedConnectionNeverStartsARide() {
        val s = Sim()
        repeat(20) { s.tel(0, 1000); s.advance(5 * sec) }
        assertTrue(s.actions.isEmpty())
    }

    @Test fun rideStartsOnSpeedAndKeepsTheConnectOdometer() {
        val s = Sim()
        s.tel(0, 1000)
        s.advance(5 * sec)
        s.tel(30, 1000)
        assertEquals(listOf(StartRide(startOdoKm = 1000, atMillis = s.now)), s.actions)
    }

    @Test fun rideStartsWhenOdometerPassesTheConnectValue() {
        val s = Sim()
        s.tel(0, 1000)
        s.advance(5 * sec)
        s.tel(0, 1001)
        assertEquals(1, s.all<StartRide>().size)
        assertEquals(1000, s.all<StartRide>().single().startOdoKm)
    }

    @Test fun linkDownBeforeAnyRideForgetsTheConnectOdometer() {
        val s = Sim()
        s.tel(0, 1000)
        s.rules.onLinkDown()
        s.advance(5 * sec)
        // Reconnect with a higher odometer: this must be a new baseline, not "moved".
        s.tel(0, 1050)
        assertTrue(s.actions.isEmpty())
    }

    // ── chai break: 8 min key-off ───────────────────────────────────────────────

    @Test fun chaiBreakEightMinutesKeyOffIsOneStopInTheSameRide() {
        val s = Sim()
        s.startRiding()
        s.telFor(5 * min, speed = 40)
        s.telFor(10 * sec, speed = 0)          // bike stops, key off
        val lastSeen = s.now
        s.rules.onLinkDown()
        s.ticksFor(8 * min)
        s.tel(0)                               // key on again, same ride

        val open = s.all<OpenStop>().single()
        assertEquals(StopKind.KEY_OFF, open.kind)
        assertEquals(lastSeen, open.startedAtMillis)
        val openedAt = s.log.first { it.second is OpenStop }.first
        assertEquals(lastSeen + 2 * min, openedAt)
        assertEquals(CloseStop(s.now), s.all<CloseStop>().single())
        assertEquals(8 * min, s.now - lastSeen)
        assertEquals(Continue(8 * min), s.all<Continue>().single())
        assertTrue(s.all<EndRide>().isEmpty())
        assertEquals(1, s.all<StartRide>().size)
    }

    // ── fuel stop: 4 min key-off ────────────────────────────────────────────────

    @Test fun fuelStopFourMinutesKeyOffIsOneStop() {
        val s = Sim()
        s.startRiding()
        s.telFor(10 * sec, speed = 0)
        val lastSeen = s.now
        s.rules.onLinkDown()
        s.ticksFor(4 * min)
        s.tel(0)

        assertEquals(OpenStop(StopKind.KEY_OFF, lastSeen, null, null), s.all<OpenStop>().single())
        assertEquals(CloseStop(lastSeen + 4 * min), s.all<CloseStop>().single())
        assertTrue(s.all<EndRide>().isEmpty())
    }

    @Test fun keyOffUnderTwoMinutesIsNotAStop() {
        val s = Sim()
        s.startRiding()
        s.telFor(10 * sec, speed = 0)
        s.rules.onLinkDown()
        s.ticksFor(110 * sec)
        s.tel(0)

        assertTrue(s.all<OpenStop>().isEmpty())
        assertTrue(s.all<EndRide>().isEmpty())
        assertEquals(1, s.all<Continue>().size)   // 110 s gap is past the 90 s grace
    }

    @Test fun lateReturnWithoutATickStillRecordsTheStop() {
        val s = Sim()
        s.startRiding()
        s.telFor(10 * sec, speed = 0)
        val lastSeen = s.now
        s.rules.onLinkDown()
        s.advance(8 * min)          // process was frozen: no tick ran
        s.tel(0)

        assertEquals(lastSeen, s.all<OpenStop>().single().startedAtMillis)
        assertEquals(s.now, s.all<CloseStop>().single().endedAtMillis)
        assertTrue(s.all<EndRide>().isEmpty())
    }

    // ── traffic jam: 6 min at 0 km/h, link up ───────────────────────────────────

    @Test fun trafficJamSixMinutesAtZeroIsOneIdleStop() {
        val s = Sim()
        s.startRiding()
        s.telFor(30 * sec, speed = 40)
        s.advance(5 * sec)
        s.tel(0)
        val stoppedAt = s.now
        s.telFor(6 * min, speed = 0)
        s.advance(5 * sec)
        s.tel(25)

        val open = s.all<OpenStop>().single()
        assertEquals(StopKind.IDLE, open.kind)
        assertEquals(stoppedAt, open.startedAtMillis)
        assertEquals(stoppedAt + 5 * min, s.log.first { it.second is OpenStop }.first)
        assertEquals(s.now, s.all<CloseStop>().single().endedAtMillis)
        assertTrue(s.all<Continue>().isEmpty())
        assertTrue(s.all<EndRide>().isEmpty())
    }

    @Test fun fourMinutesAtZeroIsNotAStop() {
        val s = Sim()
        s.startRiding()
        s.tel(0)
        s.telFor(4 * min, speed = 0)
        s.tel(30)
        assertTrue(s.all<OpenStop>().isEmpty())
    }

    // ── dropout at speed ────────────────────────────────────────────────────────

    @Test fun fortySecondDropoutAtSpeedDoesNothing() {
        val s = Sim()
        s.startRiding()
        s.telFor(60 * sec, speed = 40)
        val before = s.log.size
        s.rules.onLinkDown()
        s.ticksFor(40 * sec)
        s.tel(40)

        assertEquals(before, s.log.size)
    }

    @Test fun threeMinuteDropoutAtSpeedWithoutGpsRecordsNoStop() {
        val s = Sim()
        s.startRiding()
        s.telFor(60 * sec, speed = 40)
        s.rules.onLinkDown()
        s.ticksFor(3 * min)
        s.tel(40)

        assertTrue(s.all<OpenStop>().isEmpty())
        assertTrue(s.all<EndRide>().isEmpty())
        assertEquals(1, s.all<Continue>().size)
    }

    @Test fun fifteenMinuteDropoutWhileGpsShowsMotionKeepsTheRide() {
        val s = Sim()
        s.gps(10f, 10.000)
        s.startRiding()
        s.telFor(60 * sec, speed = 40)
        s.rules.onLinkDown()
        var lat = 10.000
        repeat(30) {                       // 30 x 30 s = 15 min, a fix every 30 s at 10 m/s
            s.advance(30 * sec)
            lat += 0.003
            s.gps(10f, lat)
            s.tick()
        }
        s.tel(40)

        assertTrue(s.all<EndRide>().isEmpty())
        assertTrue(s.all<OpenStop>().isEmpty())
        assertEquals(1, s.all<Continue>().size)
    }

    @Test fun keyOffStopClosesWhenThePhoneDrifts150m() {
        val s = Sim()
        s.gps(0f, 10.0000)
        s.startRiding()
        s.telFor(10 * sec, speed = 0)
        s.rules.onLinkDown()
        s.ticksFor(3 * min)
        assertEquals(1, s.all<OpenStop>().size)
        s.advance(10 * sec)
        s.gps(0f, 10.0020)                  // about 222 m from the anchor
        assertEquals(CloseStop(s.now), s.all<CloseStop>().single())
    }

    // ── lunch with a Maps route active: 70 min ──────────────────────────────────

    @Test fun lunchSeventyMinutesWithRouteActiveIsOneStopInTheSameRide() {
        val s = Sim()
        s.rules.onRoute(true)
        s.startRiding()
        s.telFor(10 * min, speed = 40)
        s.telFor(10 * sec, speed = 0)
        val lastSeen = s.now
        s.rules.onLinkDown()
        s.rules.onRoute(false)             // Maps clears its notification about 60 s after the last update
        s.ticksFor(70 * min)
        s.tel(0)

        assertTrue(s.all<EndRide>().isEmpty())
        assertEquals(lastSeen, s.all<OpenStop>().single().startedAtMillis)
        assertEquals(70 * min, s.all<CloseStop>().single().endedAtMillis - lastSeen)
    }

    @Test fun sameLunchWithoutARouteEndsTheRideAtTheLastSample() {
        val s = Sim()
        s.startRiding()
        s.telFor(10 * min, speed = 40, odo = 1000)
        s.advance(5 * sec)
        s.tel(0, 1012)
        val lastSeen = s.now
        s.rules.onLinkDown()
        s.ticksFor(70 * min)

        val end = s.all<EndRide>().single()
        assertEquals(lastSeen, end.endedAtMillis)
        assertEquals(1012, end.endOdoKm)
        assertTrue(end.everMoved)
        // Ended 10 min + one 30 s tick after the last sample at the latest.
        assertTrue(s.log.first { it.second is EndRide }.first - lastSeen <= 10 * min + 30 * sec)
        // The key-off stop that was open is handed to the caller to delete with the end.
        assertEquals(1, s.all<OpenStop>().size)
    }

    @Test fun returnAfterTheWindowWithoutATickEndsTheOldRideAndStartsANewOne() {
        val s = Sim()
        s.startRiding()
        s.telFor(10 * sec, speed = 0, odo = 1010)
        val lastSeen = s.now
        s.rules.onLinkDown()
        s.advance(30 * min)
        s.tel(40, 1010)

        assertEquals(EndRide(lastSeen, 1010, everMoved = true), s.all<EndRide>().single())
        assertEquals(2, s.all<StartRide>().size)
    }

    // ── crash recovery ──────────────────────────────────────────────────────────

    @Test fun recoveryInsideTheWindowResumesTheRide() {
        val s = Sim()
        val lastSeen = s.now
        s.advance(5 * min)
        s.record(s.rules.restore(lastSeen, lastOdoKm = 1010, lastSpeedKmh = 0, everMoved = true, openStopKind = null))

        assertTrue(s.all<EndRide>().isEmpty())
        // Bike is back: same ride, the stop that covers the gap is closed.
        s.tel(30, 1010)
        assertEquals(1, s.all<Continue>().size)
        assertTrue(s.all<StartRide>().isEmpty())
        assertEquals(OpenStop(StopKind.KEY_OFF, lastSeen, null, null), s.all<OpenStop>().single())
        assertEquals(s.now, s.all<CloseStop>().single().endedAtMillis)
    }

    @Test fun recoveryPastTheWindowClosesTheRideAtItsLastSample() {
        val s = Sim()
        val lastSeen = s.now
        s.advance(11 * min)
        s.record(s.rules.restore(lastSeen, lastOdoKm = 1010, lastSpeedKmh = 40, everMoved = true, openStopKind = null))

        assertEquals(listOf<TripAction>(EndRide(lastSeen, 1010, everMoved = true)), s.actions)
    }

    @Test fun recoveryWithARouteActiveUsesTheLongWindow() {
        val s = Sim()
        val lastSeen = s.now
        s.advance(60 * min)
        s.rules.onRoute(true)
        s.record(s.rules.restore(lastSeen, 1010, 0, true, null))

        assertTrue(s.all<EndRide>().isEmpty())
    }

    @Test fun recoveryKeepsAnAlreadyOpenStopOpen() {
        val s = Sim()
        val lastSeen = s.now
        s.advance(5 * min)
        s.record(s.rules.restore(lastSeen, 1010, 0, true, openStopKind = StopKind.KEY_OFF))

        assertTrue(s.all<OpenStop>().isEmpty())
        s.tel(0, 1010)
        assertEquals(1, s.all<CloseStop>().size)
    }

    // ── force end ───────────────────────────────────────────────────────────────

    @Test fun forceEndWhileRidingEndsNow() {
        val s = Sim()
        s.startRiding()
        s.advance(5 * sec)
        s.tel(40, 1003)
        s.advance(2 * sec)
        s.record(s.rules.forceEnd())

        assertEquals(EndRide(s.now, 1003, everMoved = true), s.all<EndRide>().single())
        // Idempotent.
        s.record(s.rules.forceEnd())
        assertEquals(1, s.all<EndRide>().size)
    }

    @Test fun forceEndDuringALongGapEndsAtTheLastSample() {
        val s = Sim()
        s.startRiding()
        val lastSeen = s.now
        s.rules.onLinkDown()
        s.advance(5 * min)
        s.record(s.rules.forceEnd())

        assertEquals(lastSeen, s.all<EndRide>().single().endedAtMillis)
    }
}
