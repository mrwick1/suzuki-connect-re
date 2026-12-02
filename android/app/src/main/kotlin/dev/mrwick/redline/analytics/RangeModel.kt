package dev.mrwick.redline.analytics

import kotlin.math.abs

/**
 * Fuel range from the bike's 6-bar gauge (a537 `fuelBars`) and the odometer.
 *
 * Rules:
 *  - A bar change counts only after [CONFIRM_FRAMES] consecutive frames show
 *    the same new value. Flicker never commits.
 *  - When a bar goes out, the odometer of the first confirming frame is the
 *    anchor. The range counts down by odometer from the anchor.
 *  - A clean bar-to-bar segment (anchor to next anchor, one bar, no refill
 *    between) is one km-per-bar sample. The model keeps the last
 *    [MAX_SEGMENTS] samples and uses their median once [MIN_SEGMENTS] exist.
 *  - A refill is a confirmed rise of [REFILL_RISE_BARS] or more, or a confirmed
 *    rise to [FULL_BARS]. A refill drops the anchor.
 *  - The estimate is flagged when bars and the odometer-based estimate differ
 *    by more than [MISMATCH_BARS].
 *
 * Pure JVM. The clock is injected. Not thread-safe by itself; methods are
 * synchronized so a UI thread may call [setFuelLog] while frames arrive.
 *
 * Nothing here has run against a real bike.
 */
class RangeModel(
    private val clock: () -> Long,
    initialSegments: List<Double> = emptyList(),
) {
    /**
     * @property rangeKm remaining km, null when bars are 0.
     * @property kmPerBar value used for the range.
     * @property kmPerBarLearned true when [kmPerBar] is the median of learned segments.
     * @property anchored true when the range counts down from a bar-out odometer;
     *   false means the range is `bars * kmPerBar` with no countdown.
     * @property mismatch bars and the odometer estimate differ by more than one bar.
     */
    data class Estimate(
        val bars: Int,
        val rangeKm: Double?,
        val kmPerBar: Double,
        val kmPerBarLearned: Boolean,
        val anchored: Boolean,
        val mismatch: Boolean,
        val atMillis: Long,
    )

    private val segments = initialSegments.filter(::plausible).takeLast(MAX_SEGMENTS).toMutableList()
    private var confirmedBars: Int? = null
    private var anchorOdoKm: Int? = null
    private var lastOdoKm: Int? = null
    private var lastFrameMillis: Long? = null
    private var pendingBars: Int? = null
    private var pendingCount = 0
    private var pendingFirstOdoKm = 0
    private var priorKmPerBar: Double? = null

    /** Learned km-per-bar samples, oldest first. Persist these. */
    @Synchronized
    fun segments(): List<Double> = segments.toList()

    /**
     * Set the prior km-per-bar from the fuel log: full-to-full [kmPerL]
     * (see [MileageAnalytics.averageKmPerL]) times one sixth of [capacityL].
     * Pass null to clear. Used only until [MIN_SEGMENTS] samples exist.
     * hypothesis: one bar is 1/6 of the tank.
     */
    @Synchronized
    fun setFuelLog(kmPerL: Double?, capacityL: Double?) {
        priorKmPerBar = if (kmPerL != null && capacityL != null && kmPerL > 0.0 && capacityL > 0.0) {
            kmPerL * capacityL / FULL_BARS
        } else {
            null
        }
    }

    /** Feed one telemetry frame. [bars] null (no valid gauge byte) clears any pending change. */
    @Synchronized
    fun onFrame(odometerKm: Int, bars: Int?): Estimate? {
        val now = clock()
        val last = lastFrameMillis
        if (last != null && now - last > MAX_FRAME_GAP_MS) clearPending()
        lastFrameMillis = now

        val prevOdo = lastOdoKm
        if (prevOdo != null && odometerKm < prevOdo) anchorOdoKm = null
        lastOdoKm = odometerKm

        if (bars == null) {
            clearPending()
            return estimate()
        }
        val confirmed = confirmedBars
        if (confirmed == null) {
            confirmedBars = bars
        } else if (bars == confirmed) {
            clearPending()
        } else {
            if (pendingBars == bars) {
                pendingCount++
            } else {
                pendingBars = bars
                pendingCount = 1
                pendingFirstOdoKm = odometerKm
            }
            if (pendingCount >= CONFIRM_FRAMES) {
                commit(confirmed, bars, pendingFirstOdoKm)
                clearPending()
            }
        }
        return estimate()
    }

    /** Current estimate, or null before the first frame with a valid gauge. */
    @Synchronized
    fun estimate(): Estimate? {
        val bars = confirmedBars ?: return null
        val odo = lastOdoKm ?: return null
        val learned = segments.size >= MIN_SEGMENTS
        val kmPerBar = if (learned) median(segments) else priorKmPerBar ?: DEFAULT_KM_PER_BAR
        val anchor = anchorOdoKm
        val remaining = if (anchor != null) bars * kmPerBar - (odo - anchor) else bars * kmPerBar
        val mismatch = anchor != null && abs(remaining / kmPerBar - bars) > MISMATCH_BARS
        return Estimate(
            bars = bars,
            rangeKm = if (bars <= 0) null else remaining.coerceAtLeast(0.0),
            kmPerBar = kmPerBar,
            kmPerBarLearned = learned,
            anchored = anchor != null,
            mismatch = mismatch,
            atMillis = lastFrameMillis ?: clock(),
        )
    }

    private fun commit(from: Int, to: Int, odoKm: Int) {
        if (to < from) {
            val anchor = anchorOdoKm
            if (from - to == 1 && anchor != null) {
                val km = (odoKm - anchor).toDouble()
                if (plausible(km)) {
                    segments += km
                    while (segments.size > MAX_SEGMENTS) segments.removeAt(0)
                }
            }
            anchorOdoKm = odoKm
        } else {
            // Refill (+2 bars, or reaching 6) or a single-bar rise. Either way
            // the old anchor no longer describes the tank.
            anchorOdoKm = null
        }
        confirmedBars = to
    }

    private fun clearPending() {
        pendingBars = null
        pendingCount = 0
    }

    private fun plausible(km: Double) = km >= MIN_SEGMENT_KM && km <= MAX_SEGMENT_KM

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }

    companion object {
        /** Frames in a row that must show a new bar value. hypothesis: 3 stops flicker; value from the task brief. */
        const val CONFIRM_FRAMES = 3

        /** Rise that counts as a refill. Value from the task brief. */
        const val REFILL_RISE_BARS = 2

        /** Gauge maximum; `'1'..'6'` in a537 byte 24 (docs/oem-behavior.md). A rise to this counts as a refill. */
        const val FULL_BARS = 6

        /** Learned samples kept. hypothesis: 5 balances noise and adapting to riding style. */
        const val MAX_SEGMENTS = 5

        /** Samples needed before the learned value replaces the prior. Value from the task brief. */
        const val MIN_SEGMENTS = 2

        /** hypothesis: ~50 km/bar (12 L tank, 6 bars, ~45 km/L is anecdotal, not measured). */
        const val DEFAULT_KM_PER_BAR = 50.0

        /** Mismatch limit in bars. Value from the task brief. */
        const val MISMATCH_BARS = 1.0

        /** hypothesis: a gap over 60 s between frames breaks a "consecutive" run (link drop). */
        const val MAX_FRAME_GAP_MS = 60_000L

        /** hypothesis: a segment under 1 km is a gauge glitch, not a bar. */
        const val MIN_SEGMENT_KM = 1.0

        /** hypothesis: a segment over 150 km spans a missed bar change, so discard it. */
        const val MAX_SEGMENT_KM = 150.0
    }
}
