package dev.mrwick.redline.rides

import dev.mrwick.redline.data.StopKind

/** What [TripRules] asks the caller to do. */
sealed interface TripAction {
    /** Start a ride at [startOdoKm]. */
    data class StartRide(val startOdoKm: Int, val atMillis: Long) : TripAction

    /** Telemetry came back after a gap of [gapMs] and the same ride goes on. */
    data class Continue(val gapMs: Long) : TripAction

    /** Open a stop of [kind] (a [StopKind] value). [lat] and [lng] are the last phone fix, or null. */
    data class OpenStop(val kind: String, val startedAtMillis: Long, val lat: Double?, val lng: Double?) : TripAction

    /** Close the open stop. */
    data class CloseStop(val endedAtMillis: Long) : TripAction

    /**
     * End the ride at [endedAtMillis]. A stop that is still open is not part of the ride: the
     * caller deletes it.
     */
    data class EndRide(val endedAtMillis: Long, val endOdoKm: Int, val everMoved: Boolean) : TripAction
}

/**
 * Pure ride rules: when a ride starts, continues, has a stop, and ends.
 *
 * No I/O, no coroutines, not thread-safe. The caller serialises calls. Time comes from [clock]
 * (wall-clock millis).
 *
 * The bike link has no "key-off" event. A ride is open until the bike has been silent for longer
 * than the key-off window. The window is [KEY_OFF_WINDOW_MS], or [KEY_OFF_WINDOW_ROUTE_MS] when a
 * Maps route was active (the rider may leave the bike for a long lunch and come back to the route).
 * A silent bike never ends a ride sooner. In particular a BLE dropout shorter than the window
 * never does.
 *
 * Silence is counted from the "quiet" point: the last telemetry, or the last time the phone GPS
 * still showed motion during the gap (see [DropJudge]).
 *
 * hypothesis: every number here is from the W5-1 task spec or our own guess. None was measured on
 * the bike. See each constant.
 */
class TripRules(private val clock: () -> Long) {
    private enum class Phase { NO_RIDE, RIDING }

    private class Fix(val arrivedAt: Long, val lat: Double, val lng: Double, val speedKmh: Double?)
    private class Pos(val lat: Double, val lng: Double)

    private var phase = Phase.NO_RIDE

    // NO_RIDE: odometer at connect. A ride starts only when the bike moves past it.
    private var connectOdo: Int? = null

    // RIDING
    private var lastSeenAt = 0L
    private var lastOdo = 0
    private var lastSpeed = 0
    private var everMoved = false
    private var zeroSince: Long? = null
    private var openStopKind: String? = null

    // Phone side
    private var routeActive = false
    private var routeLatched = false
    private var lastFix: Fix? = null
    private var anchor: Pos? = null
    private var motionAt: Long? = null

    /** Maps-route-active flag. A route seen during the gap keeps the long window for the whole gap. */
    fun onRoute(active: Boolean) {
        routeActive = active
        if (active) routeLatched = true
    }

    /**
     * Phone GPS fix. Records motion evidence for [DropJudge] and may close a key-off stop when
     * the phone moves.
     */
    fun onGps(speedMps: Float?, lat: Double, lng: Double): List<TripAction> {
        val now = clock()
        lastFix = Fix(now, lat, lng, speedMps?.let { it * MPS_TO_KMH })
        if (phase != Phase.RIDING) return emptyList()
        val a = anchor
        if (a == null) {
            anchor = Pos(lat, lng)
            return emptyList()
        }
        val drift = DropJudge.distanceM(a.lat, a.lng, lat, lng)
        if (!DropJudge.gpsShowsMotion(lastFix!!.speedKmh, drift)) return emptyList()
        motionAt = now
        anchor = Pos(lat, lng)
        if (openStopKind == StopKind.KEY_OFF) {
            openStopKind = null
            return listOf(TripAction.CloseStop(now))
        }
        return emptyList()
    }

    /** The link dropped. Never ends a ride. Clears the connect-time odometer when no ride is open. */
    fun onLinkDown() {
        if (phase == Phase.NO_RIDE) connectOdo = null else routeLatched = routeLatched || routeActive
    }

    /** One bike telemetry sample. */
    fun onTelemetry(speedKmh: Int, odometerKm: Int): List<TripAction> {
        val now = clock()
        val out = mutableListOf<TripAction>()
        if (phase == Phase.RIDING) out += evaluateGap(now)
        if (phase == Phase.NO_RIDE) {
            // The bike streams a non-zero odometer while parked with the key on. Wait until it
            // moves (speed > 0, or the odometer passes the value seen at connect), so a parked
            // connection never logs a trip (verified on-bike 2026-06-06, see RideLogger history).
            val base = connectOdo ?: odometerKm.also { connectOdo = it }
            if (speedKmh <= 0 && odometerKm <= base) return out
            phase = Phase.RIDING
            everMoved = false
            zeroSince = null
            openStopKind = null
            motionAt = null
            lastSeenAt = now
            out += TripAction.StartRide(startOdoKm = base, atMillis = now)
        } else {
            val gap = now - lastSeenAt
            if (gap >= LINK_LOSS_GRACE_MS) {
                out += TripAction.Continue(gap)
                zeroSince = null
            }
            if (openStopKind == StopKind.KEY_OFF) {
                openStopKind = null
                out += TripAction.CloseStop(now)
            }
        }

        lastSeenAt = now
        lastOdo = odometerKm
        lastSpeed = speedKmh
        routeLatched = routeActive
        lastFix?.let { anchor = Pos(it.lat, it.lng) }
        if (speedKmh > 0) {
            everMoved = true
            zeroSince = null
            if (openStopKind == StopKind.IDLE) {
                openStopKind = null
                out += TripAction.CloseStop(now)
            }
        } else {
            val since = zeroSince ?: now.also { zeroSince = it }
            if (openStopKind == null && now - since >= STOP_IDLE_MS) {
                openStopKind = StopKind.IDLE
                out += TripAction.OpenStop(StopKind.IDLE, since, lastFix?.lat, lastFix?.lng)
            }
        }
        return out
    }

    /** Time-driven check. Call about every 30 s. May open a key-off stop or end the ride. */
    fun tick(): List<TripAction> = evaluateGap(clock())

    /** End the ride now (service teardown). Null-safe when no ride is open. */
    fun forceEnd(): List<TripAction> {
        val now = clock()
        connectOdo = null
        if (phase != Phase.RIDING) return emptyList()
        val end = if (now - lastSeenAt >= LINK_LOSS_GRACE_MS) quietSince() else now
        return finish(end)
    }

    /**
     * Resume a ride that was open when the process died. Ends it at [lastSeenAt] when it is
     * already past the key-off window, else carries on as a gap. The Maps-route flag is not
     * persisted, so only the current flag (usually false after a restart) can pick the long window.
     */
    fun restore(
        lastSeenAt: Long,
        lastOdoKm: Int,
        lastSpeedKmh: Int,
        everMoved: Boolean,
        openStopKind: String?,
    ): List<TripAction> {
        phase = Phase.RIDING
        this.lastSeenAt = lastSeenAt
        this.lastOdo = lastOdoKm
        this.lastSpeed = lastSpeedKmh
        this.everMoved = everMoved
        this.openStopKind = openStopKind
        zeroSince = null
        motionAt = null
        anchor = null
        routeLatched = routeActive
        return evaluateGap(clock())
    }

    private fun quietSince(): Long = maxOf(lastSeenAt, motionAt ?: 0L)

    private fun window(): Long = if (routeActive || routeLatched) KEY_OFF_WINDOW_ROUTE_MS else KEY_OFF_WINDOW_MS

    private fun finish(endedAt: Long): List<TripAction> {
        val action = TripAction.EndRide(endedAt, lastOdo, everMoved)
        phase = Phase.NO_RIDE
        openStopKind = null
        zeroSince = null
        motionAt = null
        anchor = null
        connectOdo = null
        return listOf(action)
    }

    private fun verdict(now: Long): DropJudge.Verdict {
        val fix = lastFix?.takeIf { it.arrivedAt > lastSeenAt && now - it.arrivedAt <= GPS_FRESH_MS }
        val drift = fix?.let { f -> anchor?.let { DropJudge.distanceM(it.lat, it.lng, f.lat, f.lng) } }
        return DropJudge.judge(lastSpeed, fix?.speedKmh, drift)
    }

    private fun evaluateGap(now: Long): List<TripAction> {
        if (phase != Phase.RIDING) return emptyList()
        val quiet = quietSince()
        if (now - quiet > window()) return finish(quiet)
        if (now - lastSeenAt < LINK_LOSS_GRACE_MS) return emptyList()
        if (openStopKind == null && now - quiet >= STOP_KEY_OFF_MS && verdict(now) == DropJudge.Verdict.KEY_OFF) {
            openStopKind = StopKind.KEY_OFF
            return listOf(TripAction.OpenStop(StopKind.KEY_OFF, quiet, lastFix?.lat, lastFix?.lng))
        }
        return emptyList()
    }

    companion object {
        private const val MPS_TO_KMH = 3.6

        /**
         * A silent link shorter than this is treated as nothing. After it, [DropJudge] runs.
         * Source: W5-1 task spec. hypothesis: not measured; PR #11 added a 20 s link watchdog,
         * so a 90 s gap is a real loss and not one missed frame.
         */
        const val LINK_LOSS_GRACE_MS = 90_000L

        /**
         * A ride ends when the bike has been silent longer than this. A return inside it
         * continues the same ride. Source: W5-1 task spec. hypothesis: not measured; chosen to
         * cover a chai break, not a meal.
         */
        const val KEY_OFF_WINDOW_MS = 10 * 60_000L

        /**
         * Same as [KEY_OFF_WINDOW_MS] while a Maps route is active. Source: W5-1 task spec.
         * hypothesis: not measured; chosen to cover a lunch stop on a long route.
         */
        const val KEY_OFF_WINDOW_ROUTE_MS = 2 * 60 * 60_000L

        /** Key-off of at least this long is a stop. Source: W5-1 task spec. hypothesis: not measured. */
        const val STOP_KEY_OFF_MS = 2 * 60_000L

        /** Standing at 0 km/h with the link up for at least this long is a stop. Source: W5-1 task spec. hypothesis: not measured. */
        const val STOP_IDLE_MS = 5 * 60_000L

        /**
         * A GPS fix older than this is not evidence of current motion. hypothesis: the phone
         * tracker emits a fix about every 100 m (RideLocationTracker), so at 6 km/h or more a
         * fix arrives at least every 60 s.
         */
        const val GPS_FRESH_MS = 60_000L
    }
}
