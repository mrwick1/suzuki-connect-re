package dev.mrwick.redline.ble

import dev.mrwick.redline.ble.PresenceAction.CONNECT_NOW
import dev.mrwick.redline.ble.PresenceAction.IDLE
import dev.mrwick.redline.ble.PresenceAction.START_SERVICE
import dev.mrwick.redline.ble.PresenceAction.USE_FALLBACK_POLICY
import dev.mrwick.redline.ble.PresenceStateMachine.Companion.PRESENCE_WINDOW_MS
import org.junit.Assert.assertEquals
import org.junit.Test

class PresenceStateMachineTest {
    private var now = 0L
    private val m = PresenceStateMachine { now }

    @Test
    fun `appeared starts the service and connects now`() {
        assertEquals(listOf(START_SERVICE, CONNECT_NOW), m.onAppeared())
    }

    @Test
    fun `appeared while the link is Ready does nothing`() {
        m.onLinkReady()
        assertEquals(emptyList<PresenceAction>(), m.onAppeared())
    }

    @Test
    fun `disappeared before any appeared leaves the plain policy alone`() {
        assertEquals(emptyList<PresenceAction>(), m.onDisappeared())
        assertEquals(emptyList<PresenceAction>(), m.onLinkLost())
    }

    @Test
    fun `disappeared in presence mode with the link down goes idle`() {
        m.onAppeared()
        assertEquals(listOf(IDLE), m.onDisappeared())
    }

    @Test
    fun `disappeared while Ready waits, then idles when the link drops`() {
        m.onAppeared()
        m.onLinkReady()
        assertEquals(emptyList<PresenceAction>(), m.onDisappeared())
        assertEquals(listOf(IDLE), m.onLinkLost())
    }

    @Test
    fun `link lost while present does not idle`() {
        m.onAppeared()
        m.onLinkReady()
        assertEquals(emptyList<PresenceAction>(), m.onLinkLost())
    }

    @Test
    fun `silent presence after link loss falls back once the window passes`() {
        m.onAppeared()
        m.onLinkReady()
        m.onLinkLost()
        now += PRESENCE_WINDOW_MS - 1
        assertEquals(emptyList<PresenceAction>(), m.onTick())
        now += 1
        assertEquals(listOf(USE_FALLBACK_POLICY), m.onTick())
        assertEquals(emptyList<PresenceAction>(), m.onTick())
    }

    @Test
    fun `a presence signal inside the window cancels the wait`() {
        m.onAppeared()
        m.onLinkReady()
        m.onLinkLost()
        now += PRESENCE_WINDOW_MS / 2
        assertEquals(listOf(START_SERVICE, CONNECT_NOW), m.onAppeared())
        now += PRESENCE_WINDOW_MS
        assertEquals(emptyList<PresenceAction>(), m.onTick())
    }

    @Test
    fun `link Ready cancels the wait`() {
        m.onAppeared()
        m.onLinkLost()
        m.onLinkReady()
        now += PRESENCE_WINDOW_MS
        assertEquals(emptyList<PresenceAction>(), m.onTick())
    }

    @Test
    fun `after fallback disappeared no longer idles, a new appeared re-enters presence`() {
        m.onAppeared()
        m.onLinkLost()
        now += PRESENCE_WINDOW_MS
        m.onTick()
        assertEquals(emptyList<PresenceAction>(), m.onDisappeared())
        m.onAppeared()
        assertEquals(listOf(IDLE), m.onDisappeared())
    }

    @Test
    fun `unsupported in presence mode with the link down restores the plain policy`() {
        m.onAppeared()
        assertEquals(listOf(USE_FALLBACK_POLICY), m.onUnsupported())
        assertEquals(emptyList<PresenceAction>(), m.onDisappeared())
    }

    @Test
    fun `unsupported from the start does nothing`() {
        assertEquals(emptyList<PresenceAction>(), m.onUnsupported())
    }
}
