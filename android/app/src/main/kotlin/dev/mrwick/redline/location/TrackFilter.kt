package dev.mrwick.redline.location

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Drops GPS fixes that are too inaccurate or that imply an impossible jump.
 *
 * Stateful: a fix is compared with the last fix this filter kept, not with the
 * last fix it saw. A rejected fix never becomes the reference.
 *
 * Rules:
 * - accuracy above [MAX_ACCURACY_M] is rejected; an unknown (null) accuracy is kept.
 * - a fix whose speed from the last kept fix is above [MAX_JUMP_SPEED_MPS] is rejected.
 * - a fix with a timestamp that does not advance past the last kept fix is rejected.
 */
class TrackFilter {

    private var last: LocationSample? = null

    /** Returns true if [fix] is kept. A kept fix becomes the new reference. */
    fun accept(fix: LocationSample): Boolean {
        val accuracy = fix.accuracyM
        if (accuracy != null && accuracy > MAX_ACCURACY_M) return false
        val prev = last
        if (prev != null) {
            val dtS = (fix.tMillis - prev.tMillis) / 1_000.0
            if (dtS <= 0.0) return false
            val speed = metresBetween(prev, fix) / dtS
            if (speed > MAX_JUMP_SPEED_MPS) return false
        }
        last = fix
        return true
    }

    internal companion object {
        /**
         * Fixes with a horizontal accuracy above this are rejected.
         * hypothesis: 30 m is a design choice, not measured on this bike.
         */
        const val MAX_ACCURACY_M = 30f

        /**
         * Implied ground speed above this is treated as a GPS jump.
         * hypothesis: 250 km/h is a design choice; the Gixxer's top speed is not in our logs.
         */
        const val MAX_JUMP_SPEED_MPS = 250.0 / 3.6

        /** Mean Earth radius, IUGG value. */
        const val EARTH_RADIUS_M = 6_371_008.8

        /** Equirectangular distance in metres. Accurate enough at ride scale. */
        fun metresBetween(a: LocationSample, b: LocationSample): Double {
            val meanLatRad = (a.lat + b.lat) / 2 * PI / 180
            val dx = (b.lng - a.lng) * PI / 180 * cos(meanLatRad) * EARTH_RADIUS_M
            val dy = (b.lat - a.lat) * PI / 180 * EARTH_RADIUS_M
            return hypot(dx, dy)
        }
    }
}
