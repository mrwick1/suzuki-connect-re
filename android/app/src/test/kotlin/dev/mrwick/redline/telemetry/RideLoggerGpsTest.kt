package dev.mrwick.redline.telemetry

import android.content.Context
import androidx.room.Room
import dev.mrwick.redline.data.GixxerDatabase
import dev.mrwick.redline.data.RideStore
import dev.mrwick.redline.location.LocationSample
import dev.mrwick.redline.protocol.TelemetryFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.PI

/** [RideLogger] GPS sink: jump fixes are not stored, and the track is thinned when the ride ends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RideLoggerGpsTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private lateinit var db: GixxerDatabase
    private lateinit var store: RideStore
    private var now = 1_700_000_000_000L

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, GixxerDatabase::class.java).allowMainThreadQueries().build()
        store = RideStore(db.rideDao())
    }

    @After fun tearDown() = db.close()

    private fun logger() = RideLogger(store = store, telemetry = MutableStateFlow(null), clock = { now })

    private fun frame(speed: Int, odo: Int) =
        TelemetryFrame(speedKmh = speed, odometerKm = odo, tripAKm = 0.0, tripBKm = 0.0, fuelBars = 5, rawByte25 = 83)

    private fun fix(t: Long, dNorthM: Double) =
        LocationSample(tMillis = t, lat = 12.0 + dNorthM / 6_371_008.8 * 180 / PI, lng = 76.0, altitudeM = null, accuracyM = 5f)

    private suspend fun RideLogger.startRide(): Long {
        onSample(frame(0, 1000)); now += 5_000
        onSample(frame(40, 1000)); now += 5_000
        return store.getAllRides().single().id
    }

    @Test fun jumpFixIsNotStored() = runBlocking {
        val l = logger()
        val id = l.startRide()
        l.onGps(fix(0, 0.0))
        l.onGps(fix(10_000, 5_000.0))   // 5 km in 10 s: a jump
        l.onGps(fix(20_000, 100.0))
        assertEquals(listOf(0L, 20_000L), store.getLocations(id).map { it.tMillis })
    }

    @Test fun straightTrackIsThinnedToItsEndsWhenTheRideEnds() = runBlocking {
        val l = logger()
        val id = l.startRide()
        repeat(20) { l.onGps(fix(it * 10_000L, it * 100.0)) }
        repeat(12) { l.onSample(frame(40, 1002)); now += 5_000 }
        l.endRide()
        assertEquals(listOf(0L, 190_000L), store.getLocations(id).map { it.tMillis })
    }
}
