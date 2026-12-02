package dev.mrwick.redline.ble.link

import dev.mrwick.redline.ble.link.ReconnectAction.Mode
import dev.mrwick.redline.ble.link.ReconnectPolicy.Companion.DEEP_SLEEP_AFTER_MS
import dev.mrwick.redline.ble.link.ReconnectPolicy.Companion.FAST_TIER_MS
import dev.mrwick.redline.ble.link.ReconnectPolicy.Companion.TIER2_DELAY_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectPolicyTest {

    private var now = 0L
    private val policy = ReconnectPolicy { now }
    private val fail = LinkEvent.ConnectFailed(133)

    @Test
    fun `begin connects directly with no delay`() {
        val a = policy.begin()
        assertEquals(Mode.DIRECT, a.mode)
        assertEquals(0L, a.delayMs)
        assertFalse(a.autoConnect)
    }

    @Test
    fun `fast tier retries directly at 2 then 5 then 10 s and keeps 10`() {
        policy.begin()
        val delays = (1..5).map { now += 1_000; policy.onEvent(fail)!!.also { assertEquals(Mode.DIRECT, it.mode) }.delayMs }
        assertEquals(listOf(2_000L, 5_000L, 10_000L, 10_000L, 10_000L), delays)
    }

    @Test
    fun `disconnect and connect failure are treated alike`() {
        policy.begin()
        assertEquals(2_000L, policy.onEvent(LinkEvent.Disconnected(8))!!.delayMs)
        assertEquals(5_000L, policy.onEvent(LinkEvent.ConnectFailed(null))!!.delayMs)
    }

    @Test
    fun `Connected alone gives no action and does not reset`() {
        policy.begin()
        policy.onEvent(fail)
        assertNull(policy.onEvent(LinkEvent.Connected))
        assertEquals(5_000L, policy.onEvent(fail)!!.delayMs)
    }

    @Test
    fun `last failure before 5 min is still fast, first at 5 min is tier 2`() {
        policy.begin()
        now = FAST_TIER_MS - 1
        val fast = policy.onEvent(fail)!!
        assertEquals(Mode.DIRECT, fast.mode)
        assertEquals(2_000L, fast.delayMs)
        now = FAST_TIER_MS
        val a = policy.onEvent(fail)!!
        assertEquals(Mode.DIRECT, a.mode)
        assertEquals(TIER2_DELAY_MS, a.delayMs)
    }

    @Test
    fun `tier 2 alternates direct and autoConnect with one scan after 2 failures`() {
        policy.begin()
        now = FAST_TIER_MS
        val modes = (1..7).map { policy.onEvent(fail)!!.mode.also { now += 40_000 } }
        assertEquals(
            listOf(Mode.DIRECT, Mode.AUTO_CONNECT, Mode.SCAN, Mode.DIRECT, Mode.AUTO_CONNECT, Mode.SCAN, Mode.DIRECT),
            modes,
        )
    }

    @Test
    fun `autoConnect flag only for AUTO_CONNECT and DEEP_SLEEP`() {
        assertTrue(ReconnectAction(Mode.AUTO_CONNECT, 0, null).autoConnect)
        assertTrue(ReconnectAction(Mode.DEEP_SLEEP, 0, null).autoConnect)
        assertFalse(ReconnectAction(Mode.DIRECT, 0, null).autoConnect)
        assertFalse(ReconnectAction(Mode.SCAN, 0, null).autoConnect)
    }

    @Test
    fun `just before 1 h is still tier 2, at 1 h is deep sleep`() {
        policy.begin()
        now = DEEP_SLEEP_AFTER_MS - 1
        assertEquals(Mode.DIRECT, policy.onEvent(fail)!!.mode)
        now = DEEP_SLEEP_AFTER_MS
        val a = policy.onEvent(fail)!!
        assertEquals(Mode.DEEP_SLEEP, a.mode)
    }

    @Test
    fun `deep sleep uses autoConnect, no timeout, and re-arms slowly`() {
        policy.begin()
        now = DEEP_SLEEP_AFTER_MS
        val first = policy.onEvent(fail)!!
        assertEquals(Mode.DEEP_SLEEP, first.mode)
        assertEquals(0L, first.delayMs)
        assertTrue(first.autoConnect)
        assertNull(first.attemptTimeoutMs)
        val again = policy.onEvent(fail)!!
        assertEquals(Mode.DEEP_SLEEP, again.mode)
        assertEquals(ReconnectPolicy.DEEP_SLEEP_RETRY_MS, again.delayMs)
    }

    @Test
    fun `no scan is ever returned in deep sleep`() {
        policy.begin()
        now = DEEP_SLEEP_AFTER_MS
        repeat(10) { assertEquals(Mode.DEEP_SLEEP, policy.onEvent(fail)!!.mode); now += 60_000 }
    }

    @Test
    fun `Ready resets the outage clock and the counters`() {
        policy.begin()
        now = DEEP_SLEEP_AFTER_MS + 5
        assertEquals(Mode.DEEP_SLEEP, policy.onEvent(fail)!!.mode)
        assertNull(policy.onEvent(LinkEvent.Ready))
        now += 1_000
        val a = policy.onEvent(LinkEvent.Disconnected(8))!!
        assertEquals(Mode.DIRECT, a.mode)
        assertEquals(2_000L, a.delayMs)
    }

    @Test
    fun `outage after Ready is measured from the first drop, not from begin`() {
        policy.begin()
        policy.onEvent(LinkEvent.Ready)
        now = 10 * 60 * 60_000L // ride lasted 10 h
        assertEquals(2_000L, policy.onEvent(LinkEvent.Disconnected(19))!!.delayMs)
        now += FAST_TIER_MS
        assertEquals(TIER2_DELAY_MS, policy.onEvent(fail)!!.delayMs)
    }

    @Test
    fun `enterDeepSleep is deep sleep at once and failures stay there`() {
        policy.begin()
        val a = policy.enterDeepSleep()
        assertEquals(Mode.DEEP_SLEEP, a.mode)
        assertEquals(0L, a.delayMs)
        assertNull(a.attemptTimeoutMs)
        now += 1_000
        assertEquals(Mode.DEEP_SLEEP, policy.onEvent(fail)!!.mode)
    }
}
