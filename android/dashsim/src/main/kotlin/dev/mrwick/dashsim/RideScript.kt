package dev.mrwick.dashsim

import dev.mrwick.redline.protocol.TelemetryFrame
import dev.mrwick.redline.protocol.finalize
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Scripted ride that produces a537 telemetry frames. Pure Kotlin: time comes only from
 * [advance], so tests drive it without a clock.
 *
 * The speed profile loops every [CYCLE_S] simulated seconds. Distance is the integral of speed.
 * Byte 25 is a warm-up curve from 30 towards 100 (modelled on the engine-temperature behaviour
 * noted in DISCOVERIES.md 2026-12-02; the curve shape itself is invented).
 */
class RideScript(multiplier: Int = 1, private val startOdometerKm: Int = 12_000) {

    var multiplier: Int = multiplier.coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER)
        set(value) { field = value.coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER) }

    /** Simulated seconds since the start of the ride. */
    var simSeconds: Double = 0.0
        private set

    private var meters = 0.0
    private var tripAStartMeters = 0.0

    /** Advance by [realMs] of real time; simulated time moves [multiplier] times faster. */
    fun advance(realMs: Long) {
        require(realMs >= 0) { "realMs must not be negative" }
        var left = realMs / 1000.0 * multiplier
        while (left > 0) {
            val dt = min(1.0, left)
            meters += speedAt(simSeconds) / 3.6 * dt
            simSeconds += dt
            left -= dt
        }
    }

    /** Zero trip A. Trip A changes only through this call. */
    fun resetTrip() {
        tripAStartMeters = meters
    }

    /** Current state as a telemetry frame, round-tripped through the protocol codec. */
    fun frame(): TelemetryFrame {
        val buf = TelemetryFrame(
            speedKmh = speedAt(simSeconds).roundToInt(),
            odometerKm = startOdometerKm + (meters / 1000).toInt(),
            tripAKm = tenthsKm(meters - tripAStartMeters),
            tripBKm = tenthsKm(meters),
            fuelBars = (6 - (meters / 1000 / KM_PER_FUEL_BAR).toInt()).coerceAtLeast(1),
            fuelEconKml = null, // bytes 25-27 = FF FF FF; byte 25 is patched below
        ).encode()
        buf[25] = warmUp(simSeconds).toByte()
        return TelemetryFrame.decode(finalize(buf))
    }

    companion object {
        const val MIN_MULTIPLIER = 1
        const val MAX_MULTIPLIER = 60
        const val CYCLE_S = 300.0
        private const val KM_PER_FUEL_BAR = 20

        private fun tenthsKm(m: Double): Double = (m / 100).toInt() / 10.0

        /** Piecewise-linear speed in km/h at simulated time [t]. */
        fun speedAt(t: Double): Double {
            val c = t % CYCLE_S
            return when {
                c < 20 -> 0.0
                c < 60 -> 50.0 * (c - 20) / 40
                c < 140 -> 50.0
                c < 180 -> 50.0 + 30.0 * (c - 140) / 40
                c < 240 -> 80.0
                c < 280 -> 80.0 * (280 - c) / 40
                else -> 0.0
            }
        }

        /** Warm-up value for byte 25: 30 at t=0, rising towards 100, never above 99. */
        fun warmUp(t: Double): Int = (30 + 70 * (1 - exp(-t / 600.0))).toInt().coerceAtMost(99)
    }
}
