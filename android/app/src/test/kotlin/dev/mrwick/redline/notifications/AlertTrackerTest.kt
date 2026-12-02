package dev.mrwick.redline.notifications

import dev.mrwick.redline.notifications.AlertClassifier.Event
import dev.mrwick.redline.notifications.AlertTracker.Companion.ANSWER_DECISION_MS
import dev.mrwick.redline.notifications.AlertTracker.Companion.MAX_BACKLOG
import dev.mrwick.redline.notifications.AlertTracker.Companion.MISSED_DEBOUNCE_MS
import dev.mrwick.redline.notifications.AlertTracker.Companion.RING_MAX_MS
import dev.mrwick.redline.notifications.AlertTracker.Companion.RING_REPEAT_MS
import dev.mrwick.redline.protocol.CallFrame
import dev.mrwick.redline.protocol.MissedCallFrame
import dev.mrwick.redline.protocol.SmsFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertTrackerTest {

    private var now = 1_000_000L
    private val t = AlertTracker { now }

    private fun notes(o: List<AlertTracker.Out>) = o.map { it.note }
    private fun msg(sender: String) = Event.Message(sender, 1, isSms = true)

    @Test fun `ring is sent at once and repeated every interval`() {
        t.setConnected(true)
        assertEquals(listOf("call"), notes(t.onEvent(Event.IncomingCall("Asha"))))
        now += RING_REPEAT_MS - 1
        assertTrue(t.tick().isEmpty())
        now += 1
        val out = t.tick()
        assertEquals(listOf("call"), notes(out))
        assertEquals("Asha", CallFrame.decode(out[0].frame).number)
        assertEquals(now + RING_REPEAT_MS, t.nextDeadline())
    }

    @Test fun `same ring event twice sends once`() {
        t.setConnected(true)
        t.onEvent(Event.IncomingCall("Asha"))
        assertTrue(t.onEvent(Event.IncomingCall("Asha")).isEmpty())
    }

    @Test fun `ring stops repeating after the cap`() {
        t.setConnected(true)
        t.onEvent(Event.IncomingCall("Asha"))
        now += RING_MAX_MS
        assertTrue(t.tick().isEmpty())
        assertNull(t.nextDeadline())
    }

    @Test fun `answered call sends no missed frame`() {
        t.setConnected(true)
        t.onEvent(Event.IncomingCall("Asha"))
        assertTrue(t.onEvent(Event.OngoingCall("Asha")).isEmpty())
        now += RING_REPEAT_MS
        assertTrue(t.tick().isEmpty())
        assertTrue(t.onEvent(Event.CallEnded("Asha")).isEmpty())
        now += ANSWER_DECISION_MS
        assertTrue(t.tick().isEmpty())
        assertNull(t.nextDeadline())
    }

    @Test fun `ring removed then ongoing within the delay is an answer`() {
        t.setConnected(true)
        t.onEvent(Event.IncomingCall("Asha"))
        t.onEvent(Event.CallEnded("Asha"))
        now += ANSWER_DECISION_MS - 1
        t.onEvent(Event.OngoingCall("Asha"))
        now += 10
        assertTrue(t.tick().isEmpty())
    }

    @Test fun `ring removed with no answer is missed after the delay`() {
        t.setConnected(true)
        t.onEvent(Event.IncomingCall("Asha"))
        assertTrue(t.onEvent(Event.CallEnded("Asha")).isEmpty())
        now += ANSWER_DECISION_MS - 1
        assertTrue(t.tick().isEmpty())
        now += 1
        val out = t.tick()
        assertEquals(listOf("missed"), notes(out))
        val f = MissedCallFrame.decode(out[0].frame)
        assertEquals("Asha", f.name)
        assertEquals(1, f.missedCount)
    }

    @Test fun `missed count accumulates and clears on dismiss`() {
        t.setConnected(true)
        fun miss(who: String): MissedCallFrame {
            t.onEvent(Event.IncomingCall(who))
            t.onEvent(Event.CallEnded(who))
            now += ANSWER_DECISION_MS
            return MissedCallFrame.decode(t.tick().single().frame)
        }
        assertEquals(1, miss("A").missedCount)
        now += MISSED_DEBOUNCE_MS
        assertEquals(2, miss("B").missedCount)
        now += MISSED_DEBOUNCE_MS
        assertEquals(3, miss("C").missedCount)
        t.onEvent(Event.MissedCleared)
        now += MISSED_DEBOUNCE_MS
        assertEquals(1, miss("D").missedCount)
    }

    @Test fun `ring while the last call is undecided decides it as missed first`() {
        t.setConnected(true)
        t.onEvent(Event.IncomingCall("A"))
        t.onEvent(Event.CallEnded("A"))
        now += 1
        assertEquals(listOf("missed", "call"), notes(t.onEvent(Event.IncomingCall("B"))))
    }

    @Test fun `messages go out at once when connected`() {
        t.setConnected(true)
        val out = t.onEvent(Event.Message("Asha", 4, isSms = false))
        val f = SmsFrame.decode(out.single().frame)
        assertEquals("Asha", f.sender)
        assertEquals(4, f.messageCount)
        assertEquals(0x57, f.typeByte)
    }

    @Test fun `alerts while disconnected replay once on ready`() {
        assertTrue(t.onEvent(msg("A")).isEmpty())
        assertTrue(t.onEvent(msg("B")).isEmpty())
        val replay = t.setConnected(true)
        assertEquals(listOf("A", "B"), replay.map { SmsFrame.decode(it.frame).sender })
        assertTrue(t.setConnected(false).isEmpty())
        assertTrue(t.setConnected(true).isEmpty())
    }

    @Test fun `ready twice in a row does not replay again`() {
        t.onEvent(msg("A"))
        assertEquals(1, t.setConnected(true).size)
        assertTrue(t.setConnected(true).isEmpty())
    }

    @Test fun `replay keeps only the newest alerts`() {
        for (i in 1..MAX_BACKLOG + 3) t.onEvent(msg("S$i"))
        val replay = t.setConnected(true).map { SmsFrame.decode(it.frame).sender }
        assertEquals(MAX_BACKLOG, replay.size)
        assertEquals("S${MAX_BACKLOG + 3}", replay.last())
        assertEquals("S4", replay.first())
    }

    @Test fun `missed calls while disconnected replay as one frame with the latest count`() {
        fun miss(who: String) {
            t.onEvent(Event.IncomingCall(who))
            t.onEvent(Event.CallEnded(who))
            now += ANSWER_DECISION_MS
            assertTrue(t.tick().isEmpty())
            now += MISSED_DEBOUNCE_MS
        }
        miss("A")
        miss("B")
        val replay = t.setConnected(true)
        val f = MissedCallFrame.decode(replay.single().frame)
        assertEquals(2, f.missedCount)
        assertEquals("B", f.name)
    }

    @Test fun `dismissing the missed notice drops a queued missed frame`() {
        t.onEvent(Event.IncomingCall("A"))
        t.onEvent(Event.CallEnded("A"))
        now += ANSWER_DECISION_MS
        t.tick()
        t.onEvent(Event.MissedCleared)
        assertTrue(t.setConnected(true).isEmpty())
    }

    @Test fun `a call still ringing when the link comes up is sent at once and not queued`() {
        t.onEvent(Event.IncomingCall("Asha"))
        assertEquals(listOf("call"), notes(t.setConnected(true)))
    }

    @Test fun `ring is not sent or queued while disconnected`() {
        assertTrue(t.onEvent(Event.IncomingCall("Asha")).isEmpty())
        t.onEvent(Event.OngoingCall("Asha"))
        assertTrue(t.setConnected(true).isEmpty())
    }
}
