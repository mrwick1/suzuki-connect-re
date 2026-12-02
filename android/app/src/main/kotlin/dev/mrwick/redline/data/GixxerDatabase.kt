package dev.mrwick.redline.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Singleton Room database for ride history.
 *
 * Schema version is 7 (v2 adds [RideLocationEntity] for GPS tracks; v3 adds
 * [FuelFillEntity] for the manual fuel-fill log; v4 adds [RideEntity.name]
 * for auto-generated trip titles + [ServiceLogEntity] for the maintenance
 * history log; v5 adds RideEntity.parentRideId + isMerged for trip merging;
 * v6 adds RideSampleEntity.rawByte25 + engineTempC; v7 adds [RideStopEntity]).
 * Destructive migration is enabled — this is acceptable pre-1.0
 * because the only persisted user data here is ride history + fuel log +
 * service log (all re-capturable / re-enterable). Settings / profile live in
 * DataStore, not in Room.
 *
 * ASSUMED: destroying the user's fuel-fill + service log on a schema bump is
 * acceptable pre-1.0 since both features are brand-new and the rider can
 * re-enter from receipts. Revisit before any external release.
 */
@Database(
    entities = [
        RideEntity::class,
        RideSampleEntity::class,
        RideLocationEntity::class,
        FuelFillEntity::class,
        ServiceLogEntity::class,
        RideStopEntity::class,
    ],
    version = 7,
    exportSchema = false,
)
abstract class GixxerDatabase : RoomDatabase() {
    /** DAO for ride + sample CRUD. */
    abstract fun rideDao(): RideDao

    /** DAO for manual fuel-fill log. */
    abstract fun fuelFillDao(): FuelFillDao

    /** DAO for the service history log. */
    abstract fun serviceLogDao(): ServiceLogDao

    companion object {
        // ASSUMED: a single process-wide DB instance is sufficient. The app has
        // no multi-process services, so the standard double-checked singleton
        // pattern is safe.
        @Volatile private var INSTANCE: GixxerDatabase? = null

        /**
         * v4→v5: add merge columns. ALTER ... ADD COLUMN is non-destructive, so
         * existing ride history survives (unlike the destructive fallback).
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rides ADD COLUMN parentRideId INTEGER")
                db.execSQL("ALTER TABLE rides ADD COLUMN isMerged INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v5→v6: add `ride_samples.rawByte25` and `ride_samples.engineTempC`.
         * ALTER ... ADD COLUMN is non-destructive. The `fuelEconKml` column stays
         * and is no longer written or read.
         *
         * Back-fill: byte 25 of the a537 frame was stored as `fuelEconKml`. Only
         * rows that are provably `byte 25 / 2` get `rawByte25 = fuelEconKml * 2`
         * and `engineTempC = rawByte25`. All other rows keep both columns null.
         * Reasoning, from the code at schema v5:
         *  - `RideLogger` stored `frame.fuelEconKmlV2 ?: frame.fuelEconKml`.
         *  - `fuelEconKmlV2` is `byte 25 / 2`. It is null only when the frame has no
         *    raw bytes or byte 25 is 0xFF. Every logged frame comes from
         *    `TelemetryFrame.decode`, so it has raw bytes.
         *  - So a stored value is `byte 25 / 2` (0.0 to 127.0 in steps of 0.5)
         *    unless byte 25 was 0xFF.
         *  - The legacy value is `(top13 + bot11 / 2048) / 10` over bytes 25-27. With
         *    bytes 26-27 = 0xFF 0xFF (every observed frame, DISCOVERIES.md
         *    2026-12-02), `bot11` is 2047. Then `top13 + 2047 / 2048` is never a
         *    whole number, so the legacy value is never a multiple of 0.5. With
         *    byte 25 = 0xFF it is at least 816.
         *  - A multiple of 0.5 in 0.0..127.0 is therefore `byte 25 / 2`. Anything
         *    else (legacy 131-371 km/L values from before V2, null) is not provable
         *    and stays null.
         * Not proven from code: an old row written with bytes 26-27 other than
         * 0xFF 0xFF by an app version before V2. The bike never sent such a frame
         * in any capture.
         */
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ride_samples ADD COLUMN rawByte25 INTEGER")
                db.execSQL("ALTER TABLE ride_samples ADD COLUMN engineTempC INTEGER")
                db.execSQL(
                    "UPDATE ride_samples SET rawByte25 = CAST(fuelEconKml * 2 AS INTEGER) " +
                        "WHERE fuelEconKml >= 0 AND fuelEconKml <= 127.0 " +
                        "AND fuelEconKml * 2 = CAST(fuelEconKml * 2 AS INTEGER)",
                )
                db.execSQL("UPDATE ride_samples SET engineTempC = rawByte25")
            }
        }

        /**
         * v6→v7: add the `ride_stops` table. CREATE TABLE is additive, so no existing
         * row is touched. The SQL is the statement Room generates for [RideStopEntity].
         */
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ride_stops` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`rideId` INTEGER NOT NULL, `startedAtMillis` INTEGER NOT NULL, `endedAtMillis` INTEGER, " +
                        "`lat` REAL, `lng` REAL, `kind` TEXT NOT NULL, " +
                        "FOREIGN KEY(`rideId`) REFERENCES `rides`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ride_stops_rideId` ON `ride_stops` (`rideId`)")
            }
        }

        /** Return the process-wide [GixxerDatabase], constructing it on first call. */
        fun get(context: Context): GixxerDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                GixxerDatabase::class.java,
                "gixxer.db",
            )
                .addMigrations(MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                .fallbackToDestructiveMigration()
                .build()
                .also { INSTANCE = it }
        }
    }
}
