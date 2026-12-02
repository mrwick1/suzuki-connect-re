package dev.mrwick.redline.ble.bridge

import dev.mrwick.redline.analytics.RangeEstimator
import dev.mrwick.redline.ble.ConnectionState
import dev.mrwick.redline.data.RideStore
import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.nav.IdleClockGenerator
import dev.mrwick.redline.notifications.NowPlayingProvider
import dev.mrwick.redline.protocol.NavFrame
import dev.mrwick.redline.telemetry.TelemetryRepository
import dev.mrwick.redline.weather.WeatherCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Slots in the cluster idle-frame rotation. */
internal enum class IdleSlot { CLOCK, NOW_PLAYING, RANGE }

// ASSUMED: 5-second cycle window for clock / now-playing / range rotation.
internal const val CYCLE_SECONDS = 5

/**
 * Rotation order, each [CYCLE_SECONDS] long: clock -> [now-playing] -> [range].
 * Optional slots collapse out when their toggle is off / no data, so the clock
 * is always shown. [tick] counts seconds.
 */
internal fun chooseIdleSlot(tick: Int, wantNowPlaying: Boolean, wantRange: Boolean): IdleSlot {
    val slots = buildList {
        add(IdleSlot.CLOCK)
        if (wantNowPlaying) add(IdleSlot.NOW_PLAYING)
        if (wantRange) add(IdleSlot.RANGE)
    }
    return slots[(tick / CYCLE_SECONDS) % slots.size]
}

/**
 * Idle cluster screen: clock + weather, now-playing, range remaining, rotating every
 * [CYCLE_SECONDS] ticks (= 5s @ 1Hz).
 *   slot CLOCK       -> clock + weather (always present)
 *   slot NOW_PLAYING -> now-playing (optional; gated on settings + active track)
 *   slot RANGE       -> estimated range remaining (optional; gated on settings)
 * With all three on, a full cycle is 15 s.
 * ASSUMED: 5-second alternation is the right cadence — short enough that the
 * rider sees the clock at a glance, long enough that they can read the info.
 * Revisit after first on-cluster trial.
 */
class IdleScreenProducer(
    private val settings: Settings,
    private val nowPlayingProvider: NowPlayingProvider,
    private val weatherCache: WeatherCache,
    private val idleClock: IdleClockGenerator,
    private val rideStore: RideStore,
    private val connectionState: StateFlow<ConnectionState>,
) {
    private lateinit var kmPerBarFlow: StateFlow<Double?>
    private lateinit var nowPlayingOnClusterFlow: StateFlow<Boolean>
    private lateinit var rangeOnClusterFlow: StateFlow<Boolean>

    /** Idle frames, 1 per second. Collect only after [start]. */
    val frames: Flow<NavFrame> = flow {
        var tick = 0
        while (true) {
            // Respect the rider's "Show clock + weather when nav idle" toggle.
            // When off, emit nothing so the cluster keeps its native idle
            // screen — and so dev tools (maneuver sweep) get a clean a531
            // channel that isn't overwritten every second.
            if (!settings.idleClockEnabled.first()) {
                delay(1_000)
                tick++
                continue
            }
            val track = nowPlayingProvider.track.value
            val wantNowPlaying = nowPlayingOnClusterFlow.value && track != null
            val wantRange = rangeOnClusterFlow.value

            val slot = chooseIdleSlot(tick, wantNowPlaying, wantRange)
            val (wcode, tbyte) = weatherCache.currentEncoded()
            val frame = when (slot) {
                IdleSlot.NOW_PLAYING -> idleClock.buildNowPlaying(track!!.forCluster())
                IdleSlot.RANGE -> {
                    val bars = TelemetryRepository.latest.value?.fuelBars
                    // Use real km/bar history; show "----" when no history yet
                    // rather than a number the rider might mistake for measured.
                    // FALLBACK_KM_PER_BAR (50.0) is ASSUMED/anecdotal — only
                    // used when kmPerBarFlow.value is non-null (it won't be
                    // until history exists; the null guard below returns null →
                    // buildRange emits "----" safely).
                    val kmPerBar = kmPerBarFlow.value
                    idleClock.buildRange(RangeEstimator.estimateRemainingKm(bars, kmPerBar))
                }
                IdleSlot.CLOCK -> idleClock.build(wcode, tempFromByte(tbyte))
            }
            emit(frame)
            delay(1_000)
            tick++
        }
    }

    fun start(scope: CoroutineScope) {
        // Sample the active media session every 5s; cheap, idempotent, and only
        // does real work when a NotificationListenerService is enabled. The 5s
        // cadence matches the cycle alternation window so a freshly-paused
        // track clears within one cycle.
        // ASSUMED: 5s sampling is responsive enough; revisit if rider notices lag
        // between hitting "play" and the cluster swap.
        // PERF (battery): only poll the active media session while the bike link is
        // Ready — that's the only consumer that matters (the cluster's now-playing
        // tile). Suspends with no MediaSession queries while disconnected.
        scope.launch {
            while (isActive) {
                connectionState.first { it is ConnectionState.Ready }
                nowPlayingProvider.refresh()
                delay(5_000)
            }
        }

        // km-per-fuel-bar derived from this rider's history (median over rides
        // with both fuelBarsStart/End). Null until enough history exists; falls
        // back to RangeEstimator.FALLBACK_KM_PER_BAR (ASSUMED ~50, flagged).
        kmPerBarFlow = rideStore.observeRides()
            .map { RangeEstimator.kmPerBar(it) }
            .stateIn(scope, SharingStarted.Eagerly, null)

        // R4: cache the DataStore booleans as hot StateFlows so the idle
        // producer can read .value instead of spinning a fresh DataStore collector
        // every tick at 1 Hz. Seeds match the defaults in Settings to avoid a
        // briefly-wrong first tick before the DataStore disk read completes.
        nowPlayingOnClusterFlow = settings.nowPlayingOnCluster
            .stateIn(scope, SharingStarted.Eagerly, true)
        rangeOnClusterFlow = settings.rangeOnCluster
            .stateIn(scope, SharingStarted.Eagerly, false)
    }
}
