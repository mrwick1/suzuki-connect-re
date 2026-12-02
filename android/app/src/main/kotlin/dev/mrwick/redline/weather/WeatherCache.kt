package dev.mrwick.redline.weather

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Waits after the 1st, 2nd, 3rd and 4th consecutive failed fetch. After that, [refreshIntervalMs] applies. */
private val RETRY_BACKOFF_MS = listOf(1L, 2L, 5L, 10L).map { it * 60_000L }

/** Snapshots older than this count as "no weather" in [WeatherCache.currentEncoded]. */
private const val MAX_SNAPSHOT_AGE_MS = 2 * 60 * 60 * 1000L

/**
 * Background poller that keeps the latest WeatherSnapshot in memory.
 * Refreshes every [refreshIntervalMs]. A failed fetch retries on [RETRY_BACKOFF_MS] first.
 */
class WeatherCache(
    private val provider: WeatherProvider,
    private val latLngProvider: suspend () -> Pair<Double, Double>?,
    private val refreshIntervalMs: Long = 30 * 60 * 1000L,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val _snapshot = MutableStateFlow<WeatherSnapshot?>(null)
    val snapshot: StateFlow<WeatherSnapshot?> = _snapshot.asStateFlow()

    private var job: Job? = null
    private var lastScope: CoroutineScope? = null
    // PERF: keep the last poll-allowed state so pause() is idempotent and
    // resume() can re-arm cheaply without callers tracking it.
    private var paused: Boolean = false

    fun start(scope: CoroutineScope) {
        if (job != null) return
        lastScope = scope
        paused = false
        job = scope.launch {
            var failures = 0
            while (true) {
                val coords = latLngProvider()
                val waitMs = if (coords == null) {
                    refreshIntervalMs
                } else {
                    val s = provider.fetchCurrent(coords.first, coords.second)
                    if (s != null) {
                        _snapshot.value = s
                        failures = 0
                        refreshIntervalMs
                    } else {
                        failures++
                        RETRY_BACKOFF_MS.getOrElse(failures - 1) { refreshIntervalMs }
                    }
                }
                delay(waitMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        lastScope = null
        paused = false
    }

    /**
     * PERF: pause the polling loop without tearing down state.
     * Callers (BikeBridgeService) invoke this after extended bike disconnect —
     * if we haven't talked to a bike in >24h we don't need fresh weather for
     * the cluster, so the open-meteo round-trip every 30 min is pure waste.
     * Snapshot is retained so the moment we resume, the heartbeat / welcome
     * frame still has a usable value to send.
     */
    fun pause() {
        if (paused) return
        paused = true
        job?.cancel()
        job = null
    }

    /**
     * PERF: resume polling if previously paused. No-op if already running or
     * never started. Safe to call on every Ready transition.
     */
    fun resume() {
        if (!paused) return
        val scope = lastScope ?: return
        paused = false
        // job==null after pause(); start() guards on that and will re-launch.
        start(scope)
    }

    /** Convenience: (suzukiCode, tempByte) tuple for a533 building. Stale or missing data gives the no-data value. */
    fun currentEncoded(): Pair<Int, Int> {
        val s = _snapshot.value
        if (s == null || nowMs() - s.fetchedAt > MAX_SNAPSHOT_AGE_MS) return SUZUKI_DEFAULT_WEATHER to 0
        return s.suzukiCode to celsiusToTempByte(s.tempCelsius)
    }
}
