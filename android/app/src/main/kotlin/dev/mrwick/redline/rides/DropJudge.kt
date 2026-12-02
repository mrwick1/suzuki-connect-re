package dev.mrwick.redline.rides

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decides whether a silent bike link is a BLE dropout (the bike is still moving) or a key-off.
 *
 * Pure. [TripRules] calls it after the link-loss grace and feeds it the last bike speed,
 * the phone GPS speed and the phone drift during the gap.
 *
 * hypothesis: none of the thresholds below is measured on the bike. They come from the W5-1
 * task spec ([DRIFT_M]) or are our own guesses ([GPS_MOVING_KMH]).
 */
object DropJudge {
    enum class Verdict { DROPOUT, KEY_OFF }

    /**
     * Phone movement during the gap that counts as "the rider is still riding".
     * Source: W5-1 task spec (150 m). hypothesis: not measured; GPS jitter near a parked bike is
     * assumed to stay below it.
     */
    const val DRIFT_M = 150.0

    /**
     * Phone GPS ground speed that counts as "moving". hypothesis: 10 km/h is above walking
     * speed, so a rider who walks away from a keyed-off bike is not mistaken for a dropout.
     */
    const val GPS_MOVING_KMH = 10.0

    /** True when the GPS speed or the drift shows that the phone is travelling. Null inputs mean "no evidence". */
    fun gpsShowsMotion(gpsSpeedKmh: Double?, driftM: Double?): Boolean =
        (gpsSpeedKmh != null && gpsSpeedKmh >= GPS_MOVING_KMH) || (driftM != null && driftM >= DRIFT_M)

    /**
     * - GPS shows motion: [Verdict.DROPOUT].
     * - No GPS evidence at all (both null) and the last bike speed was above 0: [Verdict.DROPOUT]
     *   (the bike was moving when the link went silent, and nothing says it stopped).
     * - Otherwise: [Verdict.KEY_OFF].
     */
    fun judge(lastBikeSpeedKmh: Int, gpsSpeedKmh: Double?, driftM: Double?): Verdict = when {
        gpsShowsMotion(gpsSpeedKmh, driftM) -> Verdict.DROPOUT
        gpsSpeedKmh == null && driftM == null && lastBikeSpeedKmh > 0 -> Verdict.DROPOUT
        else -> Verdict.KEY_OFF
    }

    /** Great-circle distance in metres (haversine, mean Earth radius 6 371 000 m). */
    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dLat = p2 - p1
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) + cos(p1) * cos(p2) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * 6_371_000.0 * atan2(sqrt(a), sqrt(1 - a))
    }
}
