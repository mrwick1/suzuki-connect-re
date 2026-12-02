package dev.mrwick.redline.ble.link

/** What happened on the link. Fed to [ReconnectPolicy.onEvent]. */
sealed interface LinkEvent {
    /** The link dropped. [status] is the GATT status from the stack. */
    data class Disconnected(val status: Int) : LinkEvent

    /** A connect attempt failed, timed out, or the handshake failed. [status] is null when the stack gave none. */
    data class ConnectFailed(val status: Int?) : LinkEvent

    /** Link layer is up. Not enough to reset: only [Ready] does. */
    data object Connected : LinkEvent

    /** Handshake done, writes allowed. */
    data object Ready : LinkEvent
}

/**
 * The next connect attempt: wait [delayMs], then act per [mode].
 * [attemptTimeoutMs] is how long to wait for Connected before the attempt counts as failed. Null means wait without limit.
 */
data class ReconnectAction(val mode: Mode, val delayMs: Long, val attemptTimeoutMs: Long?) {
    enum class Mode {
        /** `connectGatt(autoConnect = false)`. */
        DIRECT,

        /** `connectGatt(autoConnect = true)`. */
        AUTO_CONNECT,

        /** One scan filtered by the paired MAC, then a direct connect if it is seen. */
        SCAN,

        /** `connectGatt(autoConnect = true)` and no scans, no timeout. */
        DEEP_SLEEP,
    }

    /** Value for the `autoConnect` argument of `connectGatt`. */
    val autoConnect: Boolean get() = mode == Mode.AUTO_CONNECT || mode == Mode.DEEP_SLEEP
}

/**
 * Pure reconnect rules. No Android types. Time comes from [nowMs].
 *
 * Tiers, by time since the link was last Ready (or since [begin]):
 * 1. under [FAST_TIER_MS]: direct retries after 2, 5, then 10 s (10 s repeats).
 * 2. under [DEEP_SLEEP_AFTER_MS]: attempts cycle DIRECT, AUTO_CONNECT, SCAN. So one scan follows 2 failures in a row.
 * 3. after that: [ReconnectAction.Mode.DEEP_SLEEP].
 * [LinkEvent.Ready] resets everything.
 *
 * The tier boundaries and the 2/5/10 s steps come from the W3-1 task. Nothing here is measured on the bike.
 */
class ReconnectPolicy(private val nowMs: () -> Long) {
    private var outageStartMs: Long? = null
    private var failures = 0
    private var tier2Failures = 0
    private var deepSleeping = false

    /** First attempt for a fresh target: connect now, directly. Starts the outage clock. */
    fun begin(): ReconnectAction {
        outageStartMs = nowMs()
        failures = 0
        tier2Failures = 0
        deepSleeping = false
        return ReconnectAction(ReconnectAction.Mode.DIRECT, 0L, DIRECT_ATTEMPT_TIMEOUT_MS)
    }

    /** Go to deep sleep now (presence says the bike left). The outage clock is set so later failures stay in deep sleep. [LinkEvent.Ready] or [begin] resets it. */
    fun enterDeepSleep(): ReconnectAction {
        outageStartMs = nowMs() - DEEP_SLEEP_AFTER_MS
        deepSleeping = true
        return ReconnectAction(ReconnectAction.Mode.DEEP_SLEEP, 0L, null)
    }

    /** Returns the next attempt to make, or null when no action is needed. */
    fun onEvent(event: LinkEvent): ReconnectAction? = when (event) {
        LinkEvent.Ready -> {
            outageStartMs = null
            failures = 0
            tier2Failures = 0
            deepSleeping = false
            null
        }
        LinkEvent.Connected -> null
        is LinkEvent.Disconnected, is LinkEvent.ConnectFailed -> nextAfterFailure()
    }

    private fun nextAfterFailure(): ReconnectAction {
        val now = nowMs()
        val start = outageStartMs ?: now.also { outageStartMs = it }
        val age = now - start
        failures++
        return when {
            age >= DEEP_SLEEP_AFTER_MS -> {
                // Enter deep sleep at once. A failure while already asleep re-arms slowly.
                val delay = if (deepSleeping) DEEP_SLEEP_RETRY_MS else 0L
                deepSleeping = true
                ReconnectAction(ReconnectAction.Mode.DEEP_SLEEP, delay, null)
            }
            age >= FAST_TIER_MS -> {
                val n = tier2Failures++
                when (n % 3) {
                    0 -> ReconnectAction(ReconnectAction.Mode.DIRECT, TIER2_DELAY_MS, DIRECT_ATTEMPT_TIMEOUT_MS)
                    1 -> ReconnectAction(ReconnectAction.Mode.AUTO_CONNECT, TIER2_DELAY_MS, AUTO_ATTEMPT_TIMEOUT_MS)
                    else -> ReconnectAction(ReconnectAction.Mode.SCAN, TIER2_DELAY_MS, SCAN_TIMEOUT_MS)
                }
            }
            else -> ReconnectAction(
                ReconnectAction.Mode.DIRECT,
                FAST_DELAYS_MS[minOf(failures - 1, FAST_DELAYS_MS.lastIndex)],
                DIRECT_ATTEMPT_TIMEOUT_MS,
            )
        }
    }

    companion object {
        /** From the W3-1 task: fast direct retries at 2, 5, 10 s. The last value repeats (hypothesis: 10 s keeps repeating). */
        val FAST_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L)

        /** From the W3-1 task: fast tier lasts 5 min. */
        const val FAST_TIER_MS = 5 * 60_000L

        /** From the W3-1 task: deep sleep after 1 h without Ready. */
        const val DEEP_SLEEP_AFTER_MS = 60 * 60_000L

        /** hypothesis: 30 s between tier-2 attempts. The task gives no value. */
        const val TIER2_DELAY_MS = 30_000L

        /** hypothesis: a direct attempt that has not connected in 15 s will not. The task gives no value. */
        const val DIRECT_ATTEMPT_TIMEOUT_MS = 15_000L

        /** hypothesis: give a pending autoConnect 60 s before the next tier-2 step. The task gives no value. */
        const val AUTO_ATTEMPT_TIMEOUT_MS = 60_000L

        /** hypothesis: one filtered scan runs 15 s. The task gives no value. */
        const val SCAN_TIMEOUT_MS = 15_000L

        /** hypothesis: re-arm a failed deep-sleep autoConnect after 5 min. The task gives no value. */
        const val DEEP_SLEEP_RETRY_MS = 5 * 60_000L
    }
}
