package dev.mrwick.redline.ble.link

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Outbound frame queue. No Android types. One write is in flight at a time.
 *
 * Order: [Kind.ALERT] before [Kind.STATUS] before [Kind.NAV].
 * A newer STATUS or NAV frame replaces a queued one of the same kind.
 * ALERT frames are kept in order. Past [ALERT_CAP] the oldest ALERT is dropped and logged.
 *
 * Use: `val e = next()`, write `e.frame`, then `onWriteResult(ok)`.
 * [nowMs] is injected so tests can run on a fake clock.
 */
class WriteQueue(
    private val nowMs: () -> Long,
    private val log: (String) -> Unit = {},
) {
    enum class Kind { ALERT, STATUS, NAV }

    class Entry(val kind: Kind, val frame: ByteArray, val note: String?, internal val attempts: Int = 1)

    private val lock = Any()
    private val alerts = ArrayDeque<Entry>()
    private var status: Entry? = null
    private var nav: Entry? = null
    private var inFlight: Entry? = null
    private var inFlightSinceMs = 0L
    private var failStreakStartMs: Long? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private val _stuck = MutableStateFlow(false)

    /** True after [STUCK_AFTER_MS] of continuous refused or timed-out writes. Cleared by a good write or [reset]. */
    val stuck: StateFlow<Boolean> = _stuck.asStateFlow()

    fun enqueue(kind: Kind, frame: ByteArray, note: String? = null) {
        val entry = Entry(kind, frame, note)
        synchronized(lock) {
            when (kind) {
                Kind.ALERT -> {
                    alerts.addLast(entry)
                    if (alerts.size > ALERT_CAP) {
                        val dropped = alerts.removeFirst()
                        log("write queue: ALERT cap $ALERT_CAP reached, dropped oldest '${dropped.note}'")
                    }
                }
                Kind.STATUS -> status = entry
                Kind.NAV -> nav = entry
            }
        }
        wake.trySend(Unit)
    }

    /**
     * Suspends until the next frame may be written, then marks it in flight.
     * If the previous write has no result after [WRITE_TIMEOUT_MS], it counts as timed out.
     */
    suspend fun next(): Entry {
        while (true) {
            val waitMs: Long = synchronized(lock) {
                val now = nowMs()
                if (inFlight != null && now - inFlightSinceMs >= WRITE_TIMEOUT_MS) {
                    log("write queue: write '${inFlight?.note}' timed out after ${WRITE_TIMEOUT_MS}ms")
                    finishLocked(ok = false, now)
                }
                if (inFlight == null) {
                    val picked = alerts.removeFirstOrNull() ?: status?.also { status = null } ?: nav?.also { nav = null }
                    if (picked != null) {
                        inFlight = picked
                        inFlightSinceMs = now
                        return picked
                    }
                    Long.MAX_VALUE
                } else {
                    WRITE_TIMEOUT_MS - (now - inFlightSinceMs)
                }
            }
            withTimeoutOrNull(waitMs) { wake.receive() }
        }
    }

    /** Result of the write [next] returned. Ignored when nothing is in flight (for example, after a timeout). */
    fun onWriteResult(ok: Boolean) {
        synchronized(lock) { if (inFlight != null) finishLocked(ok, nowMs()) }
        wake.trySend(Unit)
    }

    /** Release the in-flight slot without a link verdict (frame skipped, not written). */
    fun discard() {
        synchronized(lock) { inFlight = null }
        wake.trySend(Unit)
    }

    /** Forget the failure streak. Call when the link becomes Ready. */
    fun reset() {
        synchronized(lock) { failStreakStartMs = null }
        _stuck.value = false
    }

    private fun finishLocked(ok: Boolean, now: Long) {
        val done = inFlight
        inFlight = null
        if (ok) {
            failStreakStartMs = null
            _stuck.value = false
            return
        }
        val start = failStreakStartMs ?: inFlightSinceMs.also { failStreakStartMs = it }
        if (now - start >= STUCK_AFTER_MS && !_stuck.value) {
            log("write queue: link stuck, writes failing for ${now - start}ms")
            _stuck.value = true
        }
        // A failed ALERT goes back to the front, so identity is not lost to one busy write.
        if (done != null && done.kind == Kind.ALERT) {
            if (done.attempts < ALERT_MAX_ATTEMPTS) {
                alerts.addFirst(Entry(done.kind, done.frame, done.note, done.attempts + 1))
            } else {
                log("write queue: ALERT '${done.note}' failed $ALERT_MAX_ATTEMPTS times, dropped")
            }
        }
    }

    companion object {
        /**
         * Must exceed BleClient.write's own bounds: up to 2 s of BUSY retries plus a 2 s ack wait.
         * The BUSY window after the handshake is about 1 s (diag log, see BleClient.write), and the
         * identity frame must survive it. A shorter outer timeout cancels that write.
         */
        const val WRITE_TIMEOUT_MS = 4_500L

        /** hypothesis: two full timed-out writes in a row (9 s) mean the link is dead. */
        const val STUCK_AFTER_MS = 2 * WRITE_TIMEOUT_MS

        /** Same cap as the old FrameWriter URGENT channel. hypothesis: 32 alerts is far more than a ride produces. */
        const val ALERT_CAP = 32

        /** hypothesis: 3 tries cover the ~1 s WRITE_REQUEST_BUSY window seen after the handshake (BleClient.write comment). */
        const val ALERT_MAX_ATTEMPTS = 3
    }
}
