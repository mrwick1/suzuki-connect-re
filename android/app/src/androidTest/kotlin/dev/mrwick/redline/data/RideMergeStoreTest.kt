package dev.mrwick.redline.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RideMergeStoreTest {

    private lateinit var db: GixxerDatabase
    private lateinit var store: RideStore

    @Before fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, GixxerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = RideStore(db.rideDao())
    }

    @After fun tearDown() { db.close() }

    /** Helper: insert a fully-ended ride and return its id. */
    private suspend fun seedRide(
        start: Long, end: Long, startOdo: Int, endOdo: Int,
        fuelStart: Int? = null, fuelEnd: Int? = null,
    ): Long {
        val id = store.startRide(startedAtMillis = start, startOdoKm = startOdo, fuelBars = fuelStart)
        store.endRide(id, endedAtMillis = end, endOdoKm = endOdo, fuelBarsEnd = fuelEnd)
        return id
    }

    @Test fun newRideDefaultsAreNotMerged() = runBlocking {
        val id = seedRide(1_000L, 2_000L, 100, 110)
        val ride = db.rideDao().getRide(id)!!
        assertNull("parentRideId defaults null", ride.parentRideId)
        assertFalse("isMerged defaults false", ride.isMerged)
    }

    @Test fun childrenAreHiddenFromGetAllRides() = runBlocking {
        val a = seedRide(1_000L, 2_000L, 100, 110)
        val b = seedRide(3_000L, 4_000L, 110, 120)
        // Manually mark b as a child of a (Task 3 will do this via mergeRides).
        db.rideDao().setParent(listOf(b), a)

        val top = store.getAllRides()
        assertEquals("only the non-child remains top-level", 1, top.size)
        assertEquals(a, top.first().id)

        val kids = store.getChildren(a)
        assertEquals(1, kids.size)
        assertEquals(b, kids.first().id)
    }

    @Test fun mergeContiguousRidesProducesParentAggregates() = runBlocking {
        // Three contiguous segments: odo 100→110→140→150. Appended sample speeds
        // (40/80/60) set each child's running max; merged parent max = 80.
        val a = seedRide(1_000L, 2_000L, 100, 110, fuelStart = 5, fuelEnd = 5)
        store.appendSample(a, 1_500L, speedKmh = 40, odometerKm = 105, tripA = 0.0, tripB = 0.0, fuelBars = 5, rawByte25 = null, engineTempC = null)
        val b = seedRide(3_000L, 4_000L, 110, 140, fuelStart = 5, fuelEnd = 4)
        store.appendSample(b, 3_500L, speedKmh = 80, odometerKm = 125, tripA = 0.0, tripB = 0.0, fuelBars = 5, rawByte25 = null, engineTempC = null)
        val c = seedRide(5_000L, 6_000L, 140, 150, fuelStart = 4, fuelEnd = 4)
        store.appendSample(c, 5_500L, speedKmh = 60, odometerKm = 145, tripA = 0.0, tripB = 0.0, fuelBars = 4, rawByte25 = null, engineTempC = null)

        val result = store.mergeRides(listOf(c, a, b)) // deliberately unsorted
        assertTrue(result is MergeResult.Success)
        val parentId = (result as MergeResult.Success).parentId

        val parent = db.rideDao().getRide(parentId)!!
        assertTrue(parent.isMerged)
        assertNull(parent.parentRideId)
        assertEquals(1_000L, parent.startedAtMillis)
        assertEquals(6_000L, parent.endedAtMillis)
        assertEquals(100, parent.startOdoKm)
        assertEquals(150, parent.endOdoKm)
        assertEquals(80, parent.maxSpeedKmh)
        assertEquals(5, parent.fuelBarsStart)
        assertEquals(4, parent.fuelBarsEnd)
        // moving-sample avg = (40+80+60)/3 = 60.0
        assertEquals(60.0, parent.avgSpeedKmh, 0.0001)
        assertEquals(3, parent.sampleCount)

        // children hidden; parent visible
        val top = store.getAllRides()
        assertEquals(1, top.size)
        assertEquals(parentId, top.first().id)
    }

    @Test fun mergeAcrossOdometerGapBridgesIt() = runBlocking {
        // a ends at 110, b starts at 120 — a 10 km stretch the bike never recorded.
        val a = seedRide(1_000L, 2_000L, 100, 110)
        val b = seedRide(3_000L, 4_000L, 120, 130)
        val result = store.mergeRides(listOf(a, b))
        assertTrue("a gap should be bridged, not rejected", result is MergeResult.Success)
        result as MergeResult.Success
        assertEquals(10, result.bridgedGapKm) // (130-100) - (10 + 10) covered = 10

        val parent = db.rideDao().getRide(result.parentId)!!
        assertEquals(100, parent.startOdoKm)
        assertEquals(130, parent.endOdoKm) // spans the whole range incl. the gap
        assertEquals(1, store.getAllRides().size)
    }

    @Test fun contiguousMergeReportsZeroGap() = runBlocking {
        val a = seedRide(1_000L, 2_000L, 100, 110)
        val b = seedRide(3_000L, 4_000L, 110, 120) // chains perfectly
        val result = store.mergeRides(listOf(a, b)) as MergeResult.Success
        assertEquals(0, result.bridgedGapKm)
    }

    @Test fun mergeRejectsFewerThanTwo() = runBlocking {
        val a = seedRide(1_000L, 2_000L, 100, 110)
        assertTrue(store.mergeRides(listOf(a)) is MergeResult.TooFew)
        assertTrue(store.mergeRides(listOf(a, a)) is MergeResult.TooFew) // distinct
    }

    @Test fun splitMergeRestoresChildren() = runBlocking {
        val a = seedRide(1_000L, 2_000L, 100, 110)
        val b = seedRide(3_000L, 4_000L, 110, 120)
        val parentId = (store.mergeRides(listOf(a, b)) as MergeResult.Success).parentId
        assertEquals(1, store.getAllRides().size)

        store.splitMerge(parentId)
        val top = store.getAllRides().map { it.id }.sorted()
        assertEquals(listOf(a, b).sorted(), top)
        assertNull("parent row deleted", db.rideDao().getRide(parentId))
    }

    @Test fun getSamplesForViewUnionsChildren() = runBlocking {
        val a = seedRide(1_000L, 2_000L, 100, 110)
        store.appendSample(a, 1_500L, speedKmh = 40, odometerKm = 105, tripA = 0.0, tripB = 0.0, fuelBars = null, rawByte25 = null, engineTempC = null)
        val b = seedRide(3_000L, 4_000L, 110, 120)
        store.appendSample(b, 3_500L, speedKmh = 80, odometerKm = 115, tripA = 0.0, tripB = 0.0, fuelBars = null, rawByte25 = null, engineTempC = null)
        val parentId = (store.mergeRides(listOf(a, b)) as MergeResult.Success).parentId

        val viewSamples = store.getSamplesForView(parentId)
        assertEquals(2, viewSamples.size)
        assertEquals(1_500L, viewSamples[0].tMillis) // chronological
        assertEquals(3_500L, viewSamples[1].tMillis)

        // a normal ride still returns just its own
        assertEquals(1, store.getSamplesForView(a).size)
    }

    @Test fun reMergeAbsorbsExistingMergePlusMissedTrip() = runBlocking {
        // Merge a + b, then realise c was missed and merge the parent + c.
        val a = seedRide(1_000L, 2_000L, 100, 110)
        val b = seedRide(3_000L, 4_000L, 110, 120)
        val p1 = (store.mergeRides(listOf(a, b)) as MergeResult.Success).parentId
        val c = seedRide(5_000L, 6_000L, 120, 130) // contiguous after b

        val result = store.mergeRides(listOf(p1, c))
        assertTrue("merging a merged trip + a new trip should succeed", result is MergeResult.Success)
        val p2 = (result as MergeResult.Success).parentId

        // Old parent is gone; only the new flat parent is top-level.
        assertNull("superseded parent deleted", db.rideDao().getRide(p1))
        val top = store.getAllRides()
        assertEquals(1, top.size)
        assertEquals(p2, top.first().id)

        // New parent spans a..c and its children are the original leaves (not p1).
        val parent = db.rideDao().getRide(p2)!!
        assertEquals(100, parent.startOdoKm)
        assertEquals(130, parent.endOdoKm)
        assertEquals(listOf(a, b, c).sorted(), store.getChildren(p2).map { it.id }.sorted())

        // Split-back yields the three original segments.
        store.splitMerge(p2)
        assertEquals(listOf(a, b, c).sorted(), store.getAllRides().map { it.id }.sorted())
    }

    @Test fun mergeTwoMergedTrips() = runBlocking {
        val a = seedRide(1_000L, 2_000L, 100, 110)
        val b = seedRide(3_000L, 4_000L, 110, 120)
        val c = seedRide(5_000L, 6_000L, 120, 130)
        val d = seedRide(7_000L, 8_000L, 130, 140)
        val p1 = (store.mergeRides(listOf(a, b)) as MergeResult.Success).parentId
        val p2 = (store.mergeRides(listOf(c, d)) as MergeResult.Success).parentId

        val p3 = (store.mergeRides(listOf(p1, p2)) as MergeResult.Success).parentId

        assertNull(db.rideDao().getRide(p1))
        assertNull(db.rideDao().getRide(p2))
        assertEquals(1, store.getAllRides().size)
        assertEquals(listOf(a, b, c, d).sorted(), store.getChildren(p3).map { it.id }.sorted())
        val parent = db.rideDao().getRide(p3)!!
        assertEquals(100, parent.startOdoKm)
        assertEquals(140, parent.endOdoKm)
    }
}
