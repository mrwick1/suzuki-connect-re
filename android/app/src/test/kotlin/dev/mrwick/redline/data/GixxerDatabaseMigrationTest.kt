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
 * Migration 5 -> 6 on a real SQLite file. The v5 schema below is the exact SQL Room
 * generated for version 5 (`exportSchema` is off, so there is no schema JSON to load).
 * Room opens the file with only [GixxerDatabase.MIGRATION_5_6] and [GixxerDatabase.MIGRATION_6_7] registered, so a missing
 * migration or a wrong final schema fails the test instead of wiping the data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GixxerDatabaseMigrationTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val dbName = "migration-test.db"
    private var db: GixxerDatabase? = null

    @Before fun setUp() {
        ctx.deleteDatabase(dbName)
    }

    @After fun tearDown() {
        db?.close()
        ctx.deleteDatabase(dbName)
    }

    private fun createV5(populate: (SupportSQLiteDatabase) -> Unit) {
        val callback = object : SupportSQLiteOpenHelper.Callback(5) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                V5_SCHEMA.forEach(db::execSQL)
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
            .addMigrations(GixxerDatabase.MIGRATION_5_6, GixxerDatabase.MIGRATION_6_7)
            .allowMainThreadQueries()
            .build()
            .also { db = it }

    private fun SupportSQLiteDatabase.sample(id: Long, econ: Double?) = execSQL(
        "INSERT INTO ride_samples (id, rideId, tMillis, speedKmh, odometerKm, tripAKm, tripBKm, fuelBars, fuelEconKml) " +
            "VALUES ($id, 1, ${id * 1000}, 40, 12000, 1.0, 2.0, 5, ${econ ?: "NULL"})",
    )

    @Test fun backfillsOnlyValuesProvablyByte25Over2() = runBlocking {
        createV5 { d ->
            d.execSQL(
                "INSERT INTO rides (id, startedAtMillis, endedAtMillis, startOdoKm, endOdoKm, maxSpeedKmh, avgSpeedKmh, sampleCount, fuelBarsStart, fuelBarsEnd) " +
                    "VALUES (1, 1000, 9000, 12000, 12010, 60, 40.0, 9, 5, 4)",
            )
            d.execSQL("INSERT INTO fuel_fills (id, tMillis, odometerKm, litres) VALUES (1, 5000, 12000, 8.5)")
            d.sample(1, 41.5)      // V2 value: byte 25 = 83
            d.sample(2, null)      // no value
            d.sample(3, 0.0)       // byte 25 = 0
            d.sample(4, 127.0)     // highest V2 value: byte 25 = 254
            d.sample(5, 89.59995)  // legacy-decoder shape (bytes 26-27 = FF FF), not a multiple of 0.5
            d.sample(6, 307.0)     // above 127.0: not V2
            d.sample(7, 128.0)     // multiple of 0.5 but above 127.0: byte 25 = 256 is impossible
            d.sample(8, -0.5)      // negative: not V2
            d.sample(9, 41.25)     // not a multiple of 0.5
        }

        val samples = openV7().rideDao().getSamples(1)

        fun at(id: Long) = samples.single { it.id == id }
        assertEquals(83, at(1).rawByte25); assertEquals(83, at(1).engineTempC)
        assertNull(at(2).rawByte25); assertNull(at(2).engineTempC)
        assertEquals(0, at(3).rawByte25); assertEquals(0, at(3).engineTempC)
        assertEquals(254, at(4).rawByte25); assertEquals(254, at(4).engineTempC)
        for (id in 5L..9L) { assertNull("sample $id", at(id).rawByte25); assertNull("sample $id", at(id).engineTempC) }
        // The old column is kept and untouched.
        assertEquals(41.5, at(1).fuelEconKml!!, 0.0)
        assertEquals(307.0, at(6).fuelEconKml!!, 0.0)
        assertEquals(9, samples.size)
    }

    @Test fun keepsOtherRiderData() = runBlocking {
        createV5 { d ->
            d.execSQL(
                "INSERT INTO rides (id, startedAtMillis, endedAtMillis, startOdoKm, endOdoKm, maxSpeedKmh, avgSpeedKmh, sampleCount, fuelBarsStart, fuelBarsEnd) " +
                    "VALUES (1, 1000, 9000, 12000, 12010, 60, 40.0, 1, 5, 4)",
            )
            d.execSQL("INSERT INTO fuel_fills (id, tMillis, odometerKm, litres) VALUES (1, 5000, 12000, 8.5)")
            d.execSQL("INSERT INTO service_logs (id, tMillis, odometerKm, type) VALUES (1, 6000, 12000, 'oil')")
            d.sample(1, 41.5)
        }

        val opened = openV7()

        assertEquals(12010, opened.rideDao().getRide(1)!!.endOdoKm)
        assertEquals(8.5, opened.fuelFillDao().all().single().litres, 0.0)
        assertEquals("oil", opened.serviceLogDao().all().single().type)
    }

    private companion object {
        val V5_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `rides` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `startedAtMillis` INTEGER NOT NULL, `endedAtMillis` INTEGER, `startOdoKm` INTEGER NOT NULL, `endOdoKm` INTEGER, `maxSpeedKmh` INTEGER NOT NULL, `avgSpeedKmh` REAL NOT NULL, `sampleCount` INTEGER NOT NULL, `fuelBarsStart` INTEGER, `fuelBarsEnd` INTEGER, `name` TEXT, `parentRideId` INTEGER, `isMerged` INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS `ride_samples` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `rideId` INTEGER NOT NULL, `tMillis` INTEGER NOT NULL, `speedKmh` INTEGER NOT NULL, `odometerKm` INTEGER NOT NULL, `tripAKm` REAL NOT NULL, `tripBKm` REAL NOT NULL, `fuelBars` INTEGER, `fuelEconKml` REAL, FOREIGN KEY(`rideId`) REFERENCES `rides`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_ride_samples_rideId` ON `ride_samples` (`rideId`)",
            "CREATE TABLE IF NOT EXISTS `ride_locations` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `rideId` INTEGER NOT NULL, `tMillis` INTEGER NOT NULL, `lat` REAL NOT NULL, `lng` REAL NOT NULL, `altitudeM` REAL, `accuracyM` REAL, FOREIGN KEY(`rideId`) REFERENCES `rides`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_ride_locations_rideId` ON `ride_locations` (`rideId`)",
            "CREATE TABLE IF NOT EXISTS `fuel_fills` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `tMillis` INTEGER NOT NULL, `odometerKm` INTEGER NOT NULL, `litres` REAL NOT NULL, `rupees` REAL, `note` TEXT)",
            "CREATE TABLE IF NOT EXISTS `service_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `tMillis` INTEGER NOT NULL, `odometerKm` INTEGER NOT NULL, `type` TEXT NOT NULL, `rupees` REAL, `notes` TEXT)",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'c465c1e31e375f4e23c4ccd7b1d4a723')",
        )
    }
}
