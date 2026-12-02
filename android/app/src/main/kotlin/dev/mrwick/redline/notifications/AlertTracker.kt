package dev.mrwick.redline.notifications

import dev.mrwick.redline.notifications.AlertClassifier.Event
import dev.mrwick.redline.protocol.CallFrame
import dev.mrwick.redline.protocol.MissedCallFrame
import dev.mrwick.redline.protocol.SmsFrame

/**
 * Pure state machine for call and message alerts. It has no coroutines and no Android
 * objects. The caller feeds it [Event]s, link changes and ticks, and sends the returned
 * [Out]s. [nextDeadline] says when to call [tick] next.
 *
 * Every timing rule below is a hypothesis. `docs/oem-behavior.md` sections 5-7 do not record
 * the OEM rules (GAP-18 to GAP-29). The values are named constants in the companion object.
 */
class AlertTracker(private val clock: () -> Long) {

    class Out(val frame: ByteArray, val note: String)

    private sealed interface Phase {
        data object Idle : Phase
        data class Ringing(val caller: String, val since: Long, val lastSent: Long) : Phase
        data class Ended(val caller: String, val decideAt: Long) : Phase
        data object Answered : Phase
    }

    private var phase: Phase = Phase.Idle
    private var connected = false
    private var missedCount = 0
    private var lastMissedAt = Long.MIN_VALUE / 2
    private var missedCaller = ""
    private val backlog = ArrayDeque<Out>()
    private var missedInBacklog: Out? = null

    @Synchronized
    fun onEvent(event: Event): List<Out> {
        val now = clock()
        val out = ArrayList<Out>()
        when (event) {
            is Event.IncomingCall -> {
                val p = phase
                if (p is Phase.Ringing && p.caller == event.caller) return out
                if (p is Phase.Ended) decideMissed(p, now, out)
                phase = Phase.Ringing(event.caller, since = now, lastSent = now)
                if (connected) out += ring(event.caller)
            }
            // Answered. GAP-19: the OEM answer frame is not recorded, so none is sent.
            is Event.OngoingCall -> phase = Phase.Answered
            is Event.CallEnded -> when (val p = phase) {
                is Phase.Ringing -> phase = Phase.Ended(p.caller, decideAt = now + ANSWER_DECISION_MS)
                Phase.Answered -> phase = Phase.Idle
                else -> {}
            }
            is Event.Message -> {
                val frame = SmsFrame(
                    sender = event.sender,
                    messageCount = event.count,
                    silenced = true,
                    typeByte = if (event.isSms) 0x4E else 0x57,
                ).encode()
                deliverOrQueue(Out(frame, "sms"), out)
            }
            Event.MissedCleared -> {
                missedCount = 0
                missedInBacklog?.let { backlog.remove(it) }
                missedInBacklog = null
            }
            Event.Ignore -> {}
        }
        return out
    }

    @Synchronized
    fun tick(): List<Out> {
        val now = clock()
        val out = ArrayList<Out>()
        when (val p = phase) {
            is Phase.Ringing -> if (connected && now - p.since < RING_MAX_MS && now - p.lastSent >= RING_REPEAT_MS) {
                phase = p.copy(lastSent = now)
                out += ring(p.caller)
            }
            is Phase.Ended -> if (now >= p.decideAt) decideMissed(p, now, out)
            else -> {}
        }
        return out
    }

    /** Link state change. Returns the frames to replay on the Ready edge. */
    @Synchronized
    fun setConnected(ready: Boolean): List<Out> {
        val was = connected
        connected = ready
        val out = ArrayList<Out>()
        if (ready && !was) {
            out += backlog
            backlog.clear()
            missedInBacklog = null
            val p = phase
            if (p is Phase.Ringing) {
                phase = p.copy(lastSent = clock())
                out += ring(p.caller)
            }
        }
        return out
    }

    /** Wall-clock time of the next [tick] that can do something, or null. */
    @Synchronized
    fun nextDeadline(): Long? = when (val p = phase) {
        is Phase.Ringing -> if (connected && clock() - p.since < RING_MAX_MS) p.lastSent + RING_REPEAT_MS else null
        is Phase.Ended -> p.decideAt
        else -> null
    }

    private fun decideMissed(p: Phase.Ended, now: Long, out: MutableList<Out>) {
        phase = Phase.Idle
        // OEM code: the count rises only when the last rise is more than 1 s old (section 6).
        if (now - lastMissedAt <= MISSED_DEBOUNCE_MS) return
        lastMissedAt = now
        missedCount = (missedCount + 1).coerceAtMost(99)
        missedCaller = p.caller
        val frame = MissedCallFrame(name = p.caller.take(18), missedCount = missedCount, isWhatsapp = false).encode()
        val o = Out(frame, "missed")
        if (connected) {
            out += o
        } else {
            missedInBacklog?.let { backlog.remove(it) } // the newest count replaces the older one
            missedInBacklog = o
            queue(o)
        }
    }

    private fun deliverOrQueue(o: Out, out: MutableList<Out>) {
        if (connected) out += o else queue(o)
    }

    private fun queue(o: Out) {
        backlog.addLast(o)
        while (backlog.size > MAX_BACKLOG) {
            val dropped = backlog.removeFirst()
            if (dropped === missedInBacklog) missedInBacklog = null
        }
    }

    private fun ring(caller: String) =
        Out(CallFrame(number = caller.take(20), isWhatsapp = false, state = 0x31).encode(), "call")

    companion object {
        /** hypothesis (GAP-18): the OEM repeat spacing is not recorded. 10 s is the task's chosen value. */
        const val RING_REPEAT_MS = 10_000L

        /** hypothesis (GAP-18): stop repeating after 60 s so a lost removal event cannot ring forever. */
        const val RING_MAX_MS = 60_000L

        /**
         * hypothesis (GAP-19, GAP-20): after the ring notification goes away, wait this long for
         * an "ongoing" post before the call counts as missed.
         */
        const val ANSWER_DECISION_MS = 2_000L

        /** Source: `docs/oem-behavior.md` section 6, "K.o + 1000 < now". Code only, not seen on the wire. */
        const val MISSED_DEBOUNCE_MS = 1_000L

        /** hypothesis (GAP-29): how many alerts to keep while the link is down. */
        const val MAX_BACKLOG = 5
    }
}
