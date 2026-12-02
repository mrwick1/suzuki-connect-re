package dev.mrwick.redline.thermal

import dev.mrwick.redline.dashtext.DashText

/** An engine temperature alert and the text it shows on the dash. */
enum class TempAlert(val text: String) {
    WARMED_UP(DashText.WARMED_UP),
    ENGINE_HOT(DashText.ENGINE_HOT),
}

/**
 * Decides when to raise engine temperature alerts. Pure: no Android, no I/O.
 *
 * Unit of the temperature is unverified (DISCOVERIES.md 2026-12-02). Every threshold here
 * is a guess from the observed curve, not a spec.
 *
 * Rules:
 * - WARMED_UP fires once per ride, when a sample first reaches [warmC].
 * - ENGINE_HOT fires when a sample reaches [hotC], then again every [HOT_REPEAT_MS] while
 *   samples stay at or above [hotC]. After a sample at or below `hotC - HOT_REARM_DROP`,
 *   the next sample at or above [hotC] fires at once.
 * - Null samples are ignored. They do not move the clock or the ride gap.
 * - A new ride starts on [endRide], or when two samples are more than [RIDE_GAP_MS] apart.
 */
class TempAlertRules(
    private val warmC: Int,
    private val hotC: Int,
    private val clock: () -> Long,
) {
    private var warmedUp = false
    private var hotArmed = true
    private var lastHotAt = 0L
    private var lastSampleAt: Long? = null

    /** Feeds one sample. Returns the alerts to send now, in order. */
    fun onSample(tempC: Int?): List<TempAlert> {
        if (tempC == null) return emptyList()
        val now = clock()
        lastSampleAt?.let { if (now - it > RIDE_GAP_MS) endRide() }
        lastSampleAt = now

        val out = ArrayList<TempAlert>(2)
        if (!warmedUp && tempC >= warmC) {
            warmedUp = true
            out += TempAlert.WARMED_UP
        }
        if (tempC >= hotC) {
            if (hotArmed || now - lastHotAt >= HOT_REPEAT_MS) {
                hotArmed = false
                lastHotAt = now
                out += TempAlert.ENGINE_HOT
            }
        } else if (tempC <= hotC - HOT_REARM_DROP) {
            hotArmed = true
        }
        return out
    }

    /** Ride ended. The next sample starts a new ride. */
    fun endRide() {
        warmedUp = false
        hotArmed = true
        lastHotAt = 0L
        lastSampleAt = null
    }

    companion object {
        /** ENGINE HOT repeat interval while the engine stays hot. Value from the W5-4 brief. */
        const val HOT_REPEAT_MS = 5 * 60_000L

        /** Degrees below the hot threshold that re-arm ENGINE HOT. Value from the W5-4 brief. */
        const val HOT_REARM_DROP = 5

        /**
         * Sample gap that counts as a new ride when no ride-end signal reaches the rules.
         * hypothesis: 30 min. Not measured.
         */
        const val RIDE_GAP_MS = 30 * 60_000L

        /** Default warm threshold. hypothesis: unit unverified; read off the observed curve (cold start 27-34, restarts 90-107). */
        const val DEFAULT_WARM_C = 60

        /** Default hot threshold. hypothesis: unit unverified; read off the observed curve (frames.log up to 137, ride DB up to 159). */
        const val DEFAULT_HOT_C = 110
    }
}
