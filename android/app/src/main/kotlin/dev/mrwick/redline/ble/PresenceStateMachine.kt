package dev.mrwick.redline.ble

/** What the owner of a [PresenceStateMachine] must do. */
enum class PresenceAction {
    /** Start [BikeBridgeService] as a foreground service. */
    START_SERVICE,

    /** Connect directly and at once. Restarts the retry tiers. */
    CONNECT_NOW,

    /** Stop scans and pending retries. The link policy goes to deep sleep. */
    IDLE,

    /** Presence is not trusted. Go back to the plain reconnect policy. */
    USE_FALLBACK_POLICY,
}

/**
 * Pure rules for presence-driven wake. No Android types. Time comes from [nowMs].
 *
 * Two modes:
 * - Fallback (start state): the plain reconnect policy runs. The machine never asks for [PresenceAction.IDLE].
 * - Presence: entered by the first "appeared". Here "disappeared" idles the link.
 *
 * The machine fails toward Fallback. Fallback is the pre-presence behaviour.
 *
 * Nothing here is measured on the bike or the phone.
 */
class PresenceStateMachine(private val nowMs: () -> Long) {
    private enum class Mode { FALLBACK, PRESENCE }

    private var mode = Mode.FALLBACK
    private var present = false
    private var linkReady = false

    /** Set on link loss in Presence mode. Cleared by any presence signal or by link Ready. */
    private var waitingSinceMs: Long? = null

    /** The dash is in range (OS presence signal). Start the service and connect now. */
    fun onAppeared(): List<PresenceAction> {
        mode = Mode.PRESENCE
        present = true
        waitingSinceMs = null
        return if (linkReady) emptyList() else listOf(PresenceAction.START_SERVICE, PresenceAction.CONNECT_NOW)
    }

    /** The dash left range. In Presence mode, with the link down, go idle. A live link is left alone until it drops. */
    fun onDisappeared(): List<PresenceAction> {
        present = false
        waitingSinceMs = null
        return if (mode == Mode.PRESENCE && !linkReady) listOf(PresenceAction.IDLE) else emptyList()
    }

    /** Link is Ready. */
    fun onLinkReady(): List<PresenceAction> {
        linkReady = true
        waitingSinceMs = null
        return emptyList()
    }

    /** Link lost. In Presence mode, start waiting for a presence signal. If the bike already left, idle. */
    fun onLinkLost(): List<PresenceAction> {
        linkReady = false
        if (mode != Mode.PRESENCE) return emptyList()
        if (!present) return listOf(PresenceAction.IDLE)
        waitingSinceMs = nowMs()
        return emptyList()
    }

    /** The platform has no presence (API below 31) or there is no association. Use the plain policy. */
    fun onUnsupported(): List<PresenceAction> {
        val wasPresence = mode == Mode.PRESENCE
        mode = Mode.FALLBACK
        present = false
        waitingSinceMs = null
        return if (wasPresence && !linkReady) listOf(PresenceAction.USE_FALLBACK_POLICY) else emptyList()
    }

    /** Call once the wait window may have passed. Presence that stays silent for [PRESENCE_WINDOW_MS] after a link loss is not trusted. */
    fun onTick(): List<PresenceAction> {
        val since = waitingSinceMs ?: return emptyList()
        if (nowMs() - since < PRESENCE_WINDOW_MS) return emptyList()
        mode = Mode.FALLBACK
        present = false
        waitingSinceMs = null
        return listOf(PresenceAction.USE_FALLBACK_POLICY)
    }

    companion object {
        /**
         * hypothesis: if no appeared or disappeared signal arrives within 2 min after a link loss,
         * presence is stale or broken. Nothing gives this value. To verify on the bike.
         */
        const val PRESENCE_WINDOW_MS = 2 * 60_000L
    }
}
