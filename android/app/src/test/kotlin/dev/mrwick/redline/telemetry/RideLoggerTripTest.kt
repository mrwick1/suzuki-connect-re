package dev.mrwick.redline.telemetry

import android.content.Context
import androidx.room.Room
import dev.mrwick.redline.data.GixxerDatabase
import dev.mrwick.redline.data.RideStore
import dev.mrwick.redline.data.StopKind
import dev.mrwick.redline.protocol.TelemetryFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** [RideLogger] over a real in-memory Room DB and a fake clock: persistence of stops, gap handling and crash recovery. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RideLoggerTripTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private lateinit var db: GixxerDatabase
    private lateinit var store: RideStore
    private var now = 1_700_000_000_000L
    private val ended = mutableListOf<Long>()
    private val min = 60_000L

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, GixxerDatabase::class.java).allowMainThreadQueries().build()
        store = RideStore(db.rideDao())
    }

    @After fun tearDown() = db.close()

    private fun logger() = RideLogger(
        store = store,
        telemetry = MutableStateFlow(null),
        onRideEnded = { ended += it },
        clock = { now },
    )

    private fun frame(speed: Int, odo: Int = 1000) =
        TelemetryFrame(speedKmh = speed, odometerKm = odo, tripAKm = 0.0, tripBKm = 0.0, fuelBars = 5, rawByte25 = 83)

    private suspend fun RideLogger.ridePhase(minutes: Int, odo: Int) {
        onSample(frame(0, odo)); now += 5_000
        onSample(frame(40, odo)); now += 5_000
        repeat(minutes * 12) { onSample(frame(40, odo)); now += 5_000 }
    }

    @Test fun chaiBreakKeepsOneRideWithOneStop() = runBlocking {
        val l = logger()
        l.ridePhase(minutes = 3, odo = 1000)
        l.onSample(frame(0, 1010)); val lastSeen = now
        l.onLinkDown()
        repeat(16) { now += 30_000; l.tick() }          // 8 min
        l.onSample(frame(0, 1010))

        val rides = store.getAllRides()
        assertEquals(1, rides.size)
        assertNull(rides.single().endedAtMillis)
        val stop = db.rideDao().getStops(rides.single().id).single()
        assertEquals(StopKind.KEY_OFF, stop.kind)
        assertEquals(lastSeen, stop.startedAtMillis)
        assertEquals(lastSeen + 8 * min, stop.endedAtMillis)
        assertTrue(ended.isEmpty())
    }

    @Test fun gapPastTheWindowEndsTheRideAtItsLastSampleAndDropsTheOpenStop() = runBlocking {
        val l = logger()
        l.ridePhase(minutes = 5, odo = 1000)
        l.onSample(frame(0, 1012)); val lastSeen = now
        l.onLinkDown()
        repeat(30) { now += 30_000; l.tick() }          // 15 min

        val ride = store.getAllRides().single()
        assertEquals(lastSeen, ride.endedAtMillis)
        assertEquals(1012, ride.endOdoKm)
        assertNotNull(ride.name)
        assertTrue(db.rideDao().getStops(ride.id).isEmpty())
        assertEquals(listOf(ride.id), ended)
    }

    @Test fun trafficJamIsAnIdleStop() = runBlocking {
        val l = logger()
        l.ridePhase(minutes = 1, odo = 1000)
        l.onSample(frame(0)); val stoppedAt = now
        repeat(6 * 12) { now += 5_000; l.onSample(frame(0)) }
        now += 5_000; l.onSample(frame(30))

        val stop = db.rideDao().getStops(store.getAllRides().single().id).single()
        assertEquals(StopKind.IDLE, stop.kind)
        assertEquals(stoppedAt, stop.startedAtMillis)
        assertNotNull(stop.endedAtMillis)
    }

    // ── crash recovery ──────────────────────────────────────────────────────────

    @Test fun openRideInsideTheWindowIsResumedAfterARestart() = runBlocking {
        val first = logger()
        first.ridePhase(minutes = 2, odo = 1000)
        first.onSample(frame(0, 1004))   // bike stopped when the process died
        val rideId = store.getAllRides().single().id
        // Process dies here: no endRide. A new RideLogger starts 5 min later.
        now += 5 * min
        val second = logger()
        second.recover()
        second.onSample(frame(40, 1004))

        val rides = store.getAllRides()
        assertEquals(1, rides.size)
        assertEquals(rideId, rides.single().id)
        assertNull(rides.single().endedAtMillis)
        // The gap was recorded as a stop and closed when the bike came back.
        val stop = db.rideDao().getStops(rideId).single()
        assertNotNull(stop.endedAtMillis)
    }

    @Test fun openRideOlderThanTheWindowIsClosedAtItsLastSample() = runBlocking {
        val first = logger()
        first.ridePhase(minutes = 2, odo = 1000)
        val rideId = store.getAllRides().single().id
        val lastSample = db.rideDao().getLastSample(rideId)!!.tMillis
        now += 30 * min
        val second = logger()
        second.recover()

        val ride = store.getAllRides().single()
        assertEquals(lastSample, ride.endedAtMillis)
        assertEquals(listOf(rideId), ended)
        // A new connection then starts a fresh ride only when the bike moves.
        second.onSample(frame(0, 1500))
        assertEquals(1, store.getAllRides().size)
        now += 5_000; second.onSample(frame(30, 1500))
        assertEquals(2, store.getAllRides().size)
    }

    @Test fun recoveryWithNothingOpenDoesNothing() = runBlocking {
        logger().recover()
        assertTrue(store.getAllRides().isEmpty())
    }

    @Test fun endRideIsIdempotent() = runBlocking {
        val l = logger()
        l.ridePhase(minutes = 2, odo = 1000)
        l.onSample(frame(40, 1003))
        l.endRide()
        l.endRide()
        assertEquals(1, ended.size)
        assertNotNull(store.getAllRides().single().endedAtMillis)
    }
}
