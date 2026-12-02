package dev.mrwick.redline.data

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RideDeleteTreeTest {
    private lateinit var db: GixxerDatabase
    private lateinit var store: RideStore

    @Before fun setUp() {
        val ctx = RuntimeEnvironment.getApplication() as Context
        db = Room.inMemoryDatabaseBuilder(ctx, GixxerDatabase::class.java)
            .allowMainThreadQueries().build()
        store = RideStore(db.rideDao())
    }

    @After fun tearDown() = db.close()

    private fun ride(parent: Long? = null) = RideEntity(
        startedAtMillis = 1L, endedAtMillis = 2L, startOdoKm = 0, endOdoKm = 1,
        maxSpeedKmh = 0, avgSpeedKmh = 0.0, sampleCount = 0, fuelBarsStart = null,
        fuelBarsEnd = null, parentRideId = parent,
    )

    @Test fun deletingParentRemovesChildrenAndTheirRows() = runBlocking {
        val dao = db.rideDao()
        val other = dao.insertRide(ride())
        val parent = dao.insertRide(ride())
        val c1 = dao.insertRide(ride(parent))
        val c2 = dao.insertRide(ride(parent))
        dao.insertSample(RideSampleEntity(rideId = c1, tMillis = 1, speedKmh = 1, odometerKm = 1, tripAKm = 0.0, tripBKm = 0.0, fuelBars = null, fuelEconKml = null))
        dao.insertLocation(RideLocationEntity(rideId = c2, tMillis = 1, lat = 0.0, lng = 0.0, altitudeM = null, accuracyM = null))

        store.deleteRideTree(parent)

        assertEquals(null, dao.getRide(parent))
        assertEquals(null, dao.getRide(c1))
        assertEquals(null, dao.getRide(c2))
        assertEquals(0, dao.getSamples(c1).size)
        assertEquals(0, dao.getLocations(c2).size)
        assertNotNull(dao.getRide(other))
    }
}
