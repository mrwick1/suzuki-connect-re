package dev.mrwick.redline.data

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** [RideStore.appendSample] stores byte 25 and engine temp, and writes no km/L. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RideStoreEngineTempTest {
    private lateinit var db: GixxerDatabase
    private lateinit var store: RideStore

    @Before fun setUp() {
        val ctx = RuntimeEnvironment.getApplication() as Context
        db = Room.inMemoryDatabaseBuilder(ctx, GixxerDatabase::class.java)
            .allowMainThreadQueries().build()
        store = RideStore(db.rideDao())
    }

    @After fun tearDown() = db.close()

    @Test fun appendSampleStoresRawByte25AndEngineTempAndNoKml() = runBlocking {
        val id = store.startRide(startedAtMillis = 1L, startOdoKm = 100, fuelBars = 5)
        store.appendSample(id, 2L, 40, 100, 0.0, 0.0, 5, rawByte25 = 83, engineTempC = 83)
        store.appendSample(id, 3L, 40, 100, 0.0, 0.0, 5, rawByte25 = 255, engineTempC = null)

        val (a, b) = db.rideDao().getSamples(id)

        assertEquals(83, a.rawByte25); assertEquals(83, a.engineTempC)
        assertEquals(255, b.rawByte25); assertNull(b.engineTempC)
        assertNull(a.fuelEconKml); assertNull(b.fuelEconKml)
    }
}
