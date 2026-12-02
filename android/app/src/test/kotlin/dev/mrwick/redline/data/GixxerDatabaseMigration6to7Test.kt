package dev.mrwick.redline.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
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

/**
 * Migration 6 -> 7 on a real SQLite file. The v6 schema below is the SQL and identity hash
 * Room generated for version 6 (read from the generated `GixxerDatabase_Impl` at commit
 * 37bf9bd; `exportSchema` is off, so there is no schema JSON). Room opens the file with
 * only [GixxerDatabase.MIGRATION_6_7] registered and no destructive fallback, so a missing
 * migration, a destructive step or a wrong final schema fails the test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GixxerDatabaseMigration6to7Test {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val dbName = "migration-6-7-test.db"
    private var db: GixxerDatabase? = null

    @Before fun setUp() {
        ctx.deleteDatabase(dbName)
    }

    @After fun tearDown() {
        db?.close()
        ctx.deleteDatabase(dbName)
    }

    private fun createV6(populate: (SupportSQLiteDatabase) -> Unit) {
        val callback = object : SupportSQLiteOpenHelper.Callback(6) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                V6_SCHEMA.forEach(db::execSQL)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(dbName).callback(callback).build(),
        )
        populate(helper.writableDatabase)
        helper.close()
    }

    private fun openV7(): GixxerDatabase =
        Room.databaseBuilder(ctx, GixxerDatabase::class.java, dbName)
            .addMigrations(GixxerDatabase.MIGRATION_6_7)
            .allowMainThreadQueries()
            .build()
            .also { db = it }

    private fun SupportSQLiteDatabase.populate() {
        execSQL(
            "INSERT INTO rides (id, startedAtMillis, endedAtMillis, startOdoKm, endOdoKm, maxSpeedKmh, avgSpeedKmh, sampleCount, fuelBarsStart, fuelBarsEnd) " +
                "VALUES (1, 1000, 9000, 12000, 12010, 60, 40.0, 1, 5, 4)",
        )
        execSQL(
            "INSERT INTO ride_samples (id, rideId, tMillis, speedKmh, odometerKm, tripAKm, tripBKm, fuelBars, rawByte25, engineTempC) " +
                "VALUES (1, 1, 2000, 40, 12000, 1.0, 2.0, 5, 83, 83)",
        )
        execSQL("INSERT INTO ride_locations (id, rideId, tMillis, lat, lng) VALUES (1, 1, 3000, 10.0, 76.0)")
        execSQL("INSERT INTO fuel_fills (id, tMillis, odometerKm, litres) VALUES (1, 5000, 12000, 8.5)")
        execSQL("INSERT INTO service_logs (id, tMillis, odometerKm, type) VALUES (1, 6000, 12000, 'oil')")
    }

    @Test fun keepsAllRiderData() = runBlocking {
        createV6 { it.populate() }

        val opened = openV7()

        val ride = opened.rideDao().getRide(1)!!
        assertEquals(12010, ride.endOdoKm)
        assertEquals(83, opened.rideDao().getSamples(1).single().rawByte25)
        assertEquals(10.0, opened.rideDao().getLocations(1).single().lat, 0.0)
        assertEquals(8.5, opened.fuelFillDao().all().single().litres, 0.0)
        assertEquals("oil", opened.serviceLogDao().all().single().type)
    }

    @Test fun rideStopsTableWorksAndCascades() = runBlocking {
        createV6 { it.populate() }
        val dao = openV7().rideDao()

        assertEquals(emptyList<RideStopEntity>(), dao.getStops(1))
        val id = dao.insertStop(
            RideStopEntity(rideId = 1, startedAtMillis = 4000, endedAtMillis = null, lat = null, lng = null, kind = StopKind.KEY_OFF),
        )
        assertEquals(id, dao.getOpenStop(1)!!.id)
        dao.closeStop(id, 5000)
        assertNull(dao.getOpenStop(1))
        assertEquals(5000L, dao.getStops(1).single().endedAtMillis)

        dao.deleteRide(1)
        assertEquals(emptyList<RideStopEntity>(), dao.getStops(1))
    }

    private companion object {
        val V6_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `rides` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `startedAtMillis` INTEGER NOT NULL, `endedAtMillis` INTEGER, `startOdoKm` INTEGER NOT NULL, `endOdoKm` INTEGER, `maxSpeedKmh` INTEGER NOT NULL, `avgSpeedKmh` REAL NOT NULL, `sampleCount` INTEGER NOT NULL, `fuelBarsStart` INTEGER, `fuelBarsEnd` INTEGER, `name` TEXT, `parentRideId` INTEGER, `isMerged` INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS `ride_samples` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `rideId` INTEGER NOT NULL, `tMillis` INTEGER NOT NULL, `speedKmh` INTEGER NOT NULL, `odometerKm` INTEGER NOT NULL, `tripAKm` REAL NOT NULL, `tripBKm` REAL NOT NULL, `fuelBars` INTEGER, `fuelEconKml` REAL, `rawByte25` INTEGER, `engineTempC` INTEGER, FOREIGN KEY(`rideId`) REFERENCES `rides`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_ride_samples_rideId` ON `ride_samples` (`rideId`)",
            "CREATE TABLE IF NOT EXISTS `ride_locations` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `rideId` INTEGER NOT NULL, `tMillis` INTEGER NOT NULL, `lat` REAL NOT NULL, `lng` REAL NOT NULL, `altitudeM` REAL, `accuracyM` REAL, FOREIGN KEY(`rideId`) REFERENCES `rides`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_ride_locations_rideId` ON `ride_locations` (`rideId`)",
            "CREATE TABLE IF NOT EXISTS `fuel_fills` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `tMillis` INTEGER NOT NULL, `odometerKm` INTEGER NOT NULL, `litres` REAL NOT NULL, `rupees` REAL, `note` TEXT)",
            "CREATE TABLE IF NOT EXISTS `service_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `tMillis` INTEGER NOT NULL, `odometerKm` INTEGER NOT NULL, `type` TEXT NOT NULL, `rupees` REAL, `notes` TEXT)",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'a8bab6b7abb010d29ede62d3f1ecbcdf')",
        )
    }
}
