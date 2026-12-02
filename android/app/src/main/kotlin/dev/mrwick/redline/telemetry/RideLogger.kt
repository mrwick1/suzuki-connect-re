package dev.mrwick.redline.telemetry

import dev.mrwick.redline.data.RideStore
import dev.mrwick.redline.location.LocationSample
import dev.mrwick.redline.location.Rdp
import dev.mrwick.redline.location.RideLocationTracker
import dev.mrwick.redline.location.TrackFilter
import dev.mrwick.redline.protocol.TelemetryFrame
import dev.mrwick.redline.rides.TripAction
import dev.mrwick.redline.rides.TripRules
import dev.mrwick.redline.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Bridges [TelemetryRepository.latest] -> [RideStore].
 *
 * The ride rules (start on movement, link-loss grace, key-off window, stops, end) live in the
 * pure [TripRules]. This class feeds it telemetry, GPS, link and Maps-route events, and
 * persists what it returns. It no longer has its own silence watchdog.
 *
 * Owner: BikeBridgeService. Call [attach] once on service start, passing the
 * service's `lifecycleScope`. Cancel the scope (or call [endRide] from onDestroy)
 * to stop logging.
 *
 * Thread-safety: every entry point ([onSample], [onGps], [onLinkDown], [tick], [recover],
 * [endRide]) serialises on a [Mutex], so [TripRules] and `rideId` are never touched in parallel.
 */
class RideLogger(
    private val store: RideStore,
    private val telemetry: StateFlow<TelemetryFrame?>,
    private val locationTracker: RideLocationTracker? = null,
    /** True while a Maps route is active. Picks the long key-off window in [TripRules]. */
    private val routeActive: Flow<Boolean> = emptyFlow(),
    /**
     * Optional callback fired after a non-discarded ride ends, with the ride's
     * database id. Used by BikeBridgeService to publish to AppGraph.lastFinishedRideId
     * so the post-ride summary dialog can show in the UI.
     *
     * Called from a coroutine context (inside the mutex), so
     * implementations must be non-blocking.
     */
    private val onRideEnded: ((rideId: Long) -> Unit)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val rules = TripRules(clock)
    private val mutex = Mutex()
    private var rideId: Long? = null
    private var stopId: Long? = null
    // Wall-clock millis when this ride was first persisted (i.e. the first
    // moving sample landed). Captured at start so [autoName] can derive the
    // time-of-day / day-of-week tag at ride-end without depending on the wall
    // clock at end (which would mis-bucket overnight rides).
    private var startedAtMillis: Long = 0
    private var startOdo: Int = 0
    private var lastFuel: Int? = null
    private var trackerStarted: Boolean = false
    // Drops inaccurate and jump fixes before they are stored. One per ride; reset on start and recover.
    private var trackFilter = TrackFilter()

    /** Begin observing telemetry; runs until [scope] is cancelled. */
    fun attach(scope: CoroutineScope) {
        scope.launch {
            // Resume or close a ride that was open when the process died, before any new sample.
            try {
                recover()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("RideLogger", "recover failed: ${e.message}")
            }
            launch {
                while (isActive) {
                    delay(TICK_MS)
                    tick()
                }
            }
            launch { routeActive.collect { active -> mutex.withLock { rules.onRoute(active) } } }
            // GPS sink: feed the rules and pipe location samples into the store for the active ride.
            locationTracker?.let { tracker ->
                launch { tracker.samples.collect { sample -> if (sample != null) onGps(sample) } }
            }
            telemetry.collect { frame -> if (frame != null) onSample(frame) }
        }
    }

    /**
     * Pick up a ride that is still open in the database. Inside the key-off window it resumes;
     * past it, it ends at its last sample. See [TripRules.restore].
     */
    suspend fun recover() {
        mutex.withLock {
            val ride = store.rideInProgress() ?: return
            val last = store.getLastSample(ride.id)
            val stop = store.getOpenStop(ride.id)
            rideId = ride.id
            stopId = stop?.id
            trackFilter = TrackFilter()
            startedAtMillis = ride.startedAtMillis
            startOdo = ride.startOdoKm
            lastFuel = last?.fuelBars ?: ride.fuelBarsStart
            perform(
                rules.restore(
                    lastSeenAt = last?.tMillis ?: ride.startedAtMillis,
                    lastOdoKm = last?.odometerKm ?: ride.startOdoKm,
                    lastSpeedKmh = last?.speedKmh ?: 0,
                    everMoved = ride.maxSpeedKmh > 0,
                    openStopKind = stop?.kind,
                ),
                frame = null,
            )
            if (rideId != null && !trackerStarted) trackerStarted = locationTracker?.start() ?: false
        }
    }

    /** The bike link dropped. Does not end the ride: [TripRules] ends it after the key-off window. */
    suspend fun onLinkDown() {
        mutex.withLock { rules.onLinkDown() }
    }

    /** Time-driven check (key-off stop, ride end). Called by the loop in [attach]. */
    internal suspend fun tick() {
        mutex.withLock { perform(rules.tick(), frame = null) }
    }

    internal suspend fun onGps(sample: LocationSample) {
        mutex.withLock {
            perform(rules.onGps(sample.speedMps, sample.lat, sample.lng), frame = null)
            val id = rideId ?: return
            if (!trackFilter.accept(sample)) return
            store.appendLocation(
                rideId = id,
                tMillis = sample.tMillis,
                lat = sample.lat,
                lng = sample.lng,
                altitudeM = sample.altitudeM,
                accuracyM = sample.accuracyM,
            )
        }
    }

    internal suspend fun onSample(frame: TelemetryFrame) {
        if (frame.odometerKm <= 0) return
        mutex.withLock {
            perform(rules.onTelemetry(frame.speedKmh, frame.odometerKm), frame)
            val id = rideId ?: return
            store.appendSample(
                rideId = id,
                tMillis = clock(),
                speedKmh = frame.speedKmh,
                odometerKm = frame.odometerKm,
                tripA = frame.tripAKm,
                tripB = frame.tripBKm,
                fuelBars = frame.fuelBars,
                rawByte25 = frame.rawByte25,
                engineTempC = frame.engineTempC,
            )
            lastFuel = frame.fuelBars
        }
    }

    /** End the active ride (if any) now. For service teardown. Safe to call repeatedly. */
    suspend fun endRide() {
        mutex.withLock { perform(rules.forceEnd(), frame = null) }
    }

    private suspend fun perform(actions: List<TripAction>, frame: TelemetryFrame?) {
        for (a in actions) when (a) {
            is TripAction.StartRide -> {
                startOdo = a.startOdoKm
                startedAtMillis = a.atMillis
                lastFuel = frame?.fuelBars
                trackFilter = TrackFilter()
                rideId = store.startRide(
                    startedAtMillis = a.atMillis,
                    startOdoKm = a.startOdoKm,
                    fuelBars = frame?.fuelBars,
                )
                // First-sample-of-ride hook: spin up GPS tracking.
                // No-op if FINE_LOCATION not granted (tracker self-guards).
                if (!trackerStarted) trackerStarted = locationTracker?.start() ?: false
            }
            is TripAction.Continue -> Unit // Same ride goes on. Nothing to persist.
            is TripAction.OpenStop -> rideId?.let {
                stopId = store.openStop(it, a.startedAtMillis, a.lat, a.lng, a.kind)
            }
            is TripAction.CloseStop -> {
                stopId?.let { store.closeStop(it, a.endedAtMillis) }
                stopId = null
            }
            is TripAction.EndRide -> finishRide(a)
        }
    }

    private suspend fun finishRide(a: TripAction.EndRide) {
        val id = rideId
        // A stop still open when the ride ends is the end of the ride, not a stop in it.
        stopId?.let { store.deleteStop(it) }
        stopId = null
        rideId = null
        if (trackerStarted) {
            locationTracker?.stop()
            trackerStarted = false
        }
        if (id == null) return
        val distance = a.endOdoKm - startOdo
        val durationMs = a.endedAtMillis - startedAtMillis

        // Discard noise: never-moved (parked key-on capture) or a key-on/off
        // blip (moved but < 1 km in < 30 s). See shouldDiscard for full logic.
        if (shouldDiscard(a.everMoved, distance, durationMs)) {
            store.deleteRide(id)
        } else {
            // Thin the stored track: drop points within Rdp.TOLERANCE_M of the kept line.
            val track = store.getLocations(id)
            val kept = Rdp.thin(track, { it.lat }, { it.lng }).mapTo(HashSet()) { it.id }
            store.deleteLocations(track.filter { it.id !in kept }.map { it.id })
            store.endRide(
                rideId = id,
                endedAtMillis = a.endedAtMillis,
                endOdoKm = a.endOdoKm,
                fuelBarsEnd = lastFuel,
                name = autoName(startedAtMillis, distance),
            )
            onRideEnded?.invoke(id)
        }
    }

    companion object {
        // How often [TripRules.tick] runs. The key-off stop and the ride end are
        // back-dated to the last sample, so this only sets how late they are noticed.
        internal const val TICK_MS = 30_000L
        // Minimum elapsed time + distance below which a "ride" is treated as
        // noise and silently dropped on end (instead of polluting the log).
        internal const val MIN_RIDE_DURATION_MS = 30_000L

        /**
         * Whether a finishing ride is noise that should be dropped instead of
         * persisted. Discarded when it never moved (no sample ever reported
         * speed > 0) — this is what let the 2026-06-06 phantom (max speed 0)
         * leak in — or when it covered < 1 km in under [MIN_RIDE_DURATION_MS]
         * (a key-on/off blip).
         */
        fun shouldDiscard(everMoved: Boolean, distanceKm: Int, durationMs: Long): Boolean {
            if (!everMoved) return true
            return distanceKm < 1 && durationMs < MIN_RIDE_DURATION_MS
        }

        /**
         * Heuristic auto-name for a finished ride. Combines time-of-day,
         * weekday-vs-weekend, and distance signals into a short title like
         * "Morning commute (Mon)" or "Weekend ride (Sat)". User can override
         * via TripDetailScreen.
         *
         * - Time-of-day buckets: Morning 5-9, Day 10-15, Evening 16-18,
         *   Night 19-22, Late night otherwise.
         * - "commute" requires weekday + sub-20 km. Morning commutes are
         *   "Morning commute"; evening returns are "Evening commute home".
         * - Everything else is a "ride".
         *
         * Pure function; depends only on the system default timezone for
         * bucketing (which matches how the rider experiences time-of-day).
         */
        fun autoName(startedAtMillis: Long, distance: Int): String {
            val zdt = java.time.Instant.ofEpochMilli(startedAtMillis)
                .atZone(java.time.ZoneId.systemDefault())
            val hour = zdt.hour
            val dow = zdt.dayOfWeek
            val isWeekend =
                dow == java.time.DayOfWeek.SATURDAY || dow == java.time.DayOfWeek.SUNDAY
            val period = when (hour) {
                in 5..9 -> "Morning"
                in 10..15 -> "Day"
                in 16..18 -> "Evening"
                in 19..22 -> "Night"
                else -> "Late night"
            }
            val tag = when {
                isWeekend && distance > 30 -> "ride"
                !isWeekend && period == "Morning" && distance < 20 -> "commute"
                !isWeekend && period == "Evening" && distance < 20 -> "commute home"
                else -> "ride"
            }
            // 3-letter weekday tag: "Mon", "Tue", ... — keeps the title short.
            val day = dow.name.lowercase()
                .replaceFirstChar { it.uppercase() }
                .take(3)
            return "$period $tag ($day)"
        }
    }
}
