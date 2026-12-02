package dev.mrwick.redline.notifications

import android.app.Notification
import dev.mrwick.redline.notifications.AlertClassifier.Event
import org.junit.Assert.assertEquals
import org.junit.Test

class AlertClassifierTest {

    private val dialer = "com.google.android.dialer"
    private val sms = "com.google.android.apps.messaging"
    private val wa = "com.whatsapp"

    private fun classifier() = AlertClassifier { setOf(wa) }

    private data class Case(
        val name: String,
        val pkg: String,
        val category: String? = null,
        val flags: Int = 0,
        val extras: AlertExtras,
        val expected: Event,
    )

    private val cases = listOf(
        Case("incoming text", dialer, extras = AlertExtras("Asha", "Incoming call"), expected = Event.IncomingCall("Asha")),
        Case("calling text", dialer, extras = AlertExtras("Asha", "Calling"), expected = Event.IncomingCall("Asha")),
        Case("ringing title", dialer, extras = AlertExtras("Ringing: Asha", ""), expected = Event.IncomingCall("Ringing: Asha")),
        Case("ongoing call", dialer, Notification.CATEGORY_CALL, extras = AlertExtras("Asha", "Ongoing call"), expected = Event.OngoingCall("Asha")),
        Case("ongoing needs call category", dialer, extras = AlertExtras("Asha", "Ongoing call"), expected = Event.Ignore),
        Case("dialer missed post is not an event", dialer, extras = AlertExtras("Asha", "Missed call"), expected = Event.Ignore),
        Case("dialer unrelated", dialer, extras = AlertExtras("Asha", "Voicemail"), expected = Event.Ignore),
        Case("sms", sms, extras = AlertExtras("Asha", "hi", 3), expected = Event.Message("Asha", 3, isSms = true)),
        Case("sms count absent", sms, extras = AlertExtras("Asha", "hi"), expected = Event.Message("Asha", 1, isSms = true)),
        Case("sms count capped", sms, extras = AlertExtras("Asha", "hi", 500), expected = Event.Message("Asha", 99, isSms = true)),
        Case("sender cut to 20", sms, extras = AlertExtras("A".repeat(30), "hi"), expected = Event.Message("A".repeat(20), 1, isSms = true)),
        Case("allowlisted app", wa, extras = AlertExtras("Asha", "hi"), expected = Event.Message("Asha", 1, isSms = false)),
        Case("unknown app", "com.example.x", extras = AlertExtras("Asha", "hi"), expected = Event.Ignore),
        Case("group summary", sms, flags = Notification.FLAG_GROUP_SUMMARY, extras = AlertExtras("Asha", "hi"), expected = Event.Ignore),
        Case("no title", sms, extras = AlertExtras(null, "hi"), expected = Event.Ignore),
        Case("blank title", sms, extras = AlertExtras("  ", "hi"), expected = Event.Ignore),
    )

    @Test fun `classify table`() {
        for (c in cases) {
            assertEquals(c.name, c.expected, classifier().classify(c.pkg, "k", c.category, c.flags, c.extras))
        }
    }

    @Test fun `silent repost is ignored, new content is not`() {
        val c = classifier()
        val first = AlertExtras("Asha", "hi", 1)
        assertEquals(Event.Message("Asha", 1, true), c.classify(sms, "k", null, 0, first))
        assertEquals(Event.Ignore, c.classify(sms, "k", null, 0, first))
        assertEquals(Event.Message("Asha", 2, true), c.classify(sms, "k", null, 0, AlertExtras("Asha", "hi", 2)))
        assertEquals(Event.Message("Asha", 1, true), c.classify(sms, "other", null, 0, first))
    }

    @Test fun `same content is accepted again after removal`() {
        val c = classifier()
        val e = AlertExtras("Asha", "Incoming call")
        c.classify(dialer, "k", null, 0, e)
        c.classifyRemoved(dialer, "k", e)
        assertEquals(Event.IncomingCall("Asha"), c.classify(dialer, "k", null, 0, e))
    }

    @Test fun `removal of a call key ends the call`() {
        val c = classifier()
        val e = AlertExtras("Asha", "Incoming call")
        c.classify(dialer, "k", null, 0, e)
        assertEquals(Event.CallEnded("Asha"), c.classifyRemoved(dialer, "k", e))
        assertEquals(Event.Ignore, c.classifyRemoved(dialer, "k", e))
    }

    @Test fun `removal of the missed notification clears the count`() {
        assertEquals(
            Event.MissedCleared,
            classifier().classifyRemoved(dialer, "m", AlertExtras("Asha", "Missed call")),
        )
    }

    @Test fun `removal outside the dialer is ignored`() {
        assertEquals(Event.Ignore, classifier().classifyRemoved(sms, "k", AlertExtras("Asha", "hi")))
    }
}
