package dev.mrwick.redline.ui.active

import dev.mrwick.redline.telemetry.TelemetryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Process-singleton active-ride state machine.
 *
 * Observes [TelemetryRepository.latest] and manages the active-ride overlay lifecycle:
 *
 *  - [isActive] flips to true when speed > 5 km/h for 3 consecutive seconds.
 *  - [isActive] flips to false 30 seconds after speed drops to 0 (or when
 *    [dismiss] is called, which suppresses activation until speed has been 0
 *    for 30 seconds).
 *  - [currentSpeedKmh] mirrors the latest reported speed (null when disconnected).
 *
 * The state machine runs on a background coroutine scoped to the process — it starts
 * once (object initialisation) and runs for the lifetime of the app process.
 *
 * Thread safety: all [MutableStateFlow] mutations happen on the coroutine dispatcher;
 * Compose collectors on the main thread see consistent snapshots.
 */
object ActiveRideController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _isActive = MutableStateFlow(false)
    /** True when speed has exceeded the motion threshold and dismiss hasn't been called. */
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private val _currentSpeedKmh = MutableStateFlow<Int?>(null)
    /** Latest reported speed in km/h; null when no telemetry is available. */
    val currentSpeedKmh: StateFlow<Int?> = _currentSpeedKmh.asStateFlow()

    private val state = ActiveRideState()

    init {
        scope.launch {
            // Tick loop: poll TelemetryRepository.latest every second and
            // advance the state machine.
            while (true) {
                val frame = TelemetryRepository.latest.value
                _currentSpeedKmh.value = frame?.speedKmh
                state.tick(frame?.speedKmh ?: 0)
                _isActive.value = state.isActive
                delay(TICK_MS)
            }
        }
    }

    /**
     * Forces [isActive] to false and suppresses re-activation until speed has
     * been 0 for the full idle window (one ride = one dismiss).
     *
     * Called by the user single-tapping the active-ride overlay to dismiss it.
     */
    fun dismiss() {
        state.dismiss()
        _isActive.value = false
    }

    private const val TICK_MS = 1_000L
}

/**
 * Pure active-ride state machine, advanced once per second by [tick]. Split
 * out of [ActiveRideController] so it can be unit-tested without coroutines.
 */
internal class ActiveRideState {
    var isActive = false
        private set
    private var aboveTicks = 0
    private var idleTicks = 0
    private var dismissed = false

    fun tick(speedKmh: Int) {
        when {
            speedKmh > SPEED_THRESHOLD_KMH -> {
                idleTicks = 0
                aboveTicks++
                if (aboveTicks >= ACTIVATE_TICKS && !dismissed) isActive = true
            }
            speedKmh == 0 -> {
                aboveTicks = 0
                if (isActive || dismissed) {
                    idleTicks++
                    if (idleTicks >= DEACTIVATE_TICKS) {
                        isActive = false
                        dismissed = false
                        idleTicks = 0
                    }
                }
            }
            else -> aboveTicks = 0
        }
    }

    fun dismiss() {
        dismissed = true
        isActive = false
        aboveTicks = 0
        idleTicks = 0
    }

    private companion object {
        const val SPEED_THRESHOLD_KMH = 5
        /** Consecutive seconds above threshold before isActive flips true. */
        const val ACTIVATE_TICKS = 3
        /** Seconds at speed 0 before isActive flips false (and dismiss clears). */
        const val DEACTIVATE_TICKS = 30
    }
}
