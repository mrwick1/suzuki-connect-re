package dev.mrwick.redline.notifications

import android.app.Notification

/** The text fields of a notification that the classifier reads. */
data class AlertExtras(val title: String?, val text: String?, val number: Int? = null)

/**
 * Pure rules that turn one posted or removed notification into an [Event].
 *
 * Holds two small maps (last content per key, keys that belong to a call). It has no
 * clock and no Android objects, so a plain unit test can drive it.
 *
 * [allowlist] returns the packages that may send message frames besides the SMS apps.
 */
class AlertClassifier(private val allowlist: () -> Set<String>) {

    sealed interface Event {
        data class IncomingCall(val caller: String) : Event
        data class OngoingCall(val caller: String) : Event
        data class CallEnded(val caller: String) : Event
        data class Message(val sender: String, val count: Int, val isSms: Boolean) : Event

        /** The phone's "missed call" notification was dismissed. */
        data object MissedCleared : Event
        data object Ignore : Event
    }

    private val lastContent = HashMap<String, String>()
    private val callKeys = HashMap<String, String>() // key -> caller

    @Synchronized
    fun classify(packageName: String, key: String, category: String?, flags: Int, extras: AlertExtras): Event {
        if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return Event.Ignore
        val title = extras.title?.takeIf { it.isNotBlank() } ?: return Event.Ignore
        val text = extras.text.orEmpty()
        val fingerprint = "$title\u0000$text\u0000${extras.number}"
        if (lastContent[key] == fingerprint) return Event.Ignore // silent repost
        if (lastContent.size >= MAX_KEYS) lastContent.clear()
        lastContent[key] = fingerprint

        return when {
            packageName in DIALER_PACKAGES -> classifyDialer(key, category, title, text.lowercase())
            packageName in SMS_PACKAGES -> Event.Message(title.take(SENDER_MAX), count(extras), isSms = true)
            packageName in allowlist() -> Event.Message(title.take(SENDER_MAX), count(extras), isSms = false)
            else -> Event.Ignore
        }
    }

    @Synchronized
    fun classifyRemoved(packageName: String, key: String, extras: AlertExtras): Event {
        lastContent.remove(key)
        val caller = callKeys.remove(key)
        if (packageName !in DIALER_PACKAGES) return Event.Ignore
        if (caller != null) return Event.CallEnded(caller)
        val missed = "missed" in extras.title.orEmpty().lowercase() || "missed" in extras.text.orEmpty().lowercase()
        return if (missed) Event.MissedCleared else Event.Ignore
    }

    private fun classifyDialer(key: String, category: String?, title: String, text: String): Event {
        val lowerTitle = title.lowercase()
        // The tracker decides "missed" from a ring that ends unanswered, so the dialer's own
        // "missed call" post is not an event.
        if ("missed" in text || "missed" in lowerTitle) return Event.Ignore
        // The three ring markers below are the rules the old dispatcher used.
        if ("incoming" in text || "calling" in text || "ringing" in lowerTitle) {
            callKeys[key] = title
            return Event.IncomingCall(title)
        }
        // hypothesis: a dialer shows an answered call as category "call" with "ongoing" in the text.
        // To verify on a device.
        if (category == Notification.CATEGORY_CALL && "ongoing" in text) {
            callKeys[key] = title
            return Event.OngoingCall(title)
        }
        return Event.Ignore
    }

    private fun count(extras: AlertExtras) = (extras.number ?: 1).coerceIn(1, 99)

    companion object {
        private const val SENDER_MAX = 20
        private const val MAX_KEYS = 128

        // Existing list, unchanged.
        val DIALER_PACKAGES = setOf(
            "com.google.android.dialer",
            "com.android.dialer",
            "com.samsung.android.dialer",
        )
        val SMS_PACKAGES = setOf(
            "com.google.android.apps.messaging",
            "com.android.messaging",
        )
    }
}
