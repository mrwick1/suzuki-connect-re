package dev.mrwick.redline.ble.link

/**
 * Pure silence rule. While the link is Ready, no type `'7'` (a537) frame for [timeoutMs] means the link is dead.
 * Time comes from [nowMs]. The Ready moment counts as activity, so the bike gets the full window after Ready.
 */
class SilenceWatchdog(
    private val nowMs: () -> Long,
    private val timeoutMs: Long = SILENCE_TIMEOUT_MS,
) {
    private var lastActivityMs: Long? = null

    /** Link became Ready: start the window. */
    fun onReady() { lastActivityMs = nowMs() }

    /** Link left Ready: stop checking. */
    fun onNotReady() { lastActivityMs = null }

    /** A type `'7'` frame arrived. Ignored when not Ready. */
    fun onFrame7() { if (lastActivityMs != null) lastActivityMs = nowMs() }

    /** True when Ready and silent for [timeoutMs] or more. */
    fun isSilent(): Boolean = lastActivityMs?.let { nowMs() - it >= timeoutMs } ?: false

    /** Milliseconds until [isSilent] can turn true, or null when not Ready. */
    fun remainingMs(): Long? = lastActivityMs?.let { (timeoutMs - (nowMs() - it)).coerceAtLeast(0L) }

    companion object {
        /**
         * 4 missed frames. The bike sends a537 about every 5 s (NOTES.md "every ~5 sec", 163 frames in the M0 capture).
         * hypothesis: 4 misses is a good trade between false reconnects and slow detection.
         */
        const val SILENCE_TIMEOUT_MS = 20_000L
    }
}
