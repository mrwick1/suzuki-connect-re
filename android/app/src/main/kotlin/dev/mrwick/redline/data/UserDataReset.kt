package dev.mrwick.redline.data

import android.content.Context

/** One user-data store that can wipe itself. */
fun interface DataClearer {
    suspend fun clear()
}

/**
 * Clears every user-data store for "Reset all data". Every clearer runs even if
 * an earlier one fails; the first failure is rethrown at the end.
 */
class UserDataReset(private val clearers: List<DataClearer>) {
    suspend fun resetAll() {
        var first: Throwable? = null
        for (c in clearers) {
            try {
                c.clear()
            } catch (t: Throwable) {
                if (first == null) first = t
            }
        }
        first?.let { throw it }
    }

    companion object {
        /** Reset covering rides (with samples/locations), fuel fills, service logs, ride meta, greetings and journey dismissals. */
        fun forContext(context: Context): UserDataReset {
            val db = GixxerDatabase.get(context)
            val rides = RideStore(db.rideDao())
            val fuel = FuelStore(db.fuelFillDao())
            val service = ServiceLogStore(db.serviceLogDao())
            val meta = RideMetaStore(context)
            val greetings = Greetings(context)
            val dismiss = JourneyDismissStore(context)
            return UserDataReset(
                listOf(
                    DataClearer { rides.deleteAllRides() },
                    DataClearer { fuel.clear() },
                    DataClearer { service.clear() },
                    DataClearer { meta.clear() },
                    DataClearer { greetings.clear() },
                    DataClearer { dismiss.clear() },
                ),
            )
        }
    }
}
