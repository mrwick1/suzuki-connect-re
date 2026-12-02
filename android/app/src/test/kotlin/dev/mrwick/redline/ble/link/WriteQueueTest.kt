package dev.mrwick.redline.ble.link

import dev.mrwick.redline.ble.link.WriteQueue.Kind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WriteQueueTest {

    private fun f(b: Int) = ByteArray(30) { b.toByte() }

    private fun kotlinx.coroutines.test.TestScope.queue(logs: MutableList<String> = mutableListOf()) =
        WriteQueue({ currentTime }, { logs += it })

    @Test
    fun `priority order is ALERT then STATUS then NAV`() = runTest {
        val q = queue()
        q.enqueue(Kind.NAV, f(1), "nav")
        q.enqueue(Kind.STATUS, f(2), "hb")
        q.enqueue(Kind.ALERT, f(3), "sms")
        val order = mutableListOf<String?>()
        repeat(3) { order += q.next().note; q.onWriteResult(true) }
        assertEquals(listOf<String?>("sms", "hb", "nav"), order)
    }

    @Test
    fun `newer STATUS and NAV replace the queued one`() = runTest {
        val q = queue()
        q.enqueue(Kind.STATUS, f(1), "hb1")
        q.enqueue(Kind.STATUS, f(2), "hb2")
        q.enqueue(Kind.NAV, f(3), "nav1")
        q.enqueue(Kind.NAV, f(4), "nav2")
        val a = q.next(); q.onWriteResult(true)
        val b = q.next(); q.onWriteResult(true)
        assertEquals("hb2", a.note)
        assertEquals("nav2", b.note)
    }

    @Test
    fun `only one write is in flight`() = runTest {
        val q = queue()
        q.enqueue(Kind.STATUS, f(1), "hb")
        q.enqueue(Kind.ALERT, f(2), "a")
        val got = mutableListOf<String?>()
        val job = launch { repeat(2) { got += q.next().note } }
        runCurrent()
        assertEquals(listOf<String?>("a"), got)
        q.onWriteResult(true)
        runCurrent()
        assertEquals(listOf<String?>("a", "hb"), got)
        job.join().also { }
    }

    @Test
    fun `alerts are kept in order and never replaced`() = runTest {
        val q = queue()
        q.enqueue(Kind.ALERT, f(1), "a1")
        q.enqueue(Kind.ALERT, f(2), "a2")
        val n = mutableListOf<String?>()
        repeat(2) { n += q.next().note; q.onWriteResult(true) }
        assertEquals(listOf<String?>("a1", "a2"), n)
    }

    @Test
    fun `alert cap drops the oldest and logs`() = runTest {
        val logs = mutableListOf<String>()
        val q = queue(logs)
        repeat(WriteQueue.ALERT_CAP + 2) { q.enqueue(Kind.ALERT, f(it), "a$it") }
        assertEquals(2, logs.count { it.contains("dropped oldest") })
        val first = q.next()
        assertEquals("a2", first.note)
    }

    @Test
    fun `write with no result times out after 1 s and frees the slot`() = runTest {
        val logs = mutableListOf<String>()
        val q = queue(logs)
        q.enqueue(Kind.STATUS, f(1), "hb1")
        q.next() // never answered
        q.enqueue(Kind.NAV, f(2), "nav")
        var got: String? = null
        val job = launch { got = q.next().note }
        runCurrent()
        advanceTimeBy(WriteQueue.WRITE_TIMEOUT_MS - 1)
        runCurrent()
        assertEquals(null, got)
        advanceTimeBy(1)
        runCurrent()
        assertEquals("nav", got)
        assertTrue(logs.any { it.contains("timed out") })
        job.join()
    }

    @Test
    fun `late result after a timeout is ignored`() = runTest {
        val q = queue()
        q.enqueue(Kind.STATUS, f(1), "hb")
        q.next()
        advanceTimeBy(WriteQueue.WRITE_TIMEOUT_MS)
        q.enqueue(Kind.NAV, f(2), "nav")
        val e = q.next() // frees the timed-out slot, takes nav
        assertEquals("nav", e.note)
        q.onWriteResult(true)
        assertFalse(q.stuck.value)
    }

    @Test
    fun `stuck after STUCK_AFTER_MS of continuous failures and not before`() = runTest {
        val logs = mutableListOf<String>()
        val q = queue(logs)
        // Three timeouts back to back: failures span 0..3 x WRITE_TIMEOUT_MS.
        repeat(3) { q.enqueue(Kind.STATUS, f(it), "hb$it"); q.next(); advanceTimeBy(WriteQueue.WRITE_TIMEOUT_MS)
            if (it < 2) { assertFalse("t=${currentTime}", q.stuck.value) } }
        q.enqueue(Kind.STATUS, f(9), "last")
        q.next() // releases the third timeout, evaluates the streak
        assertTrue(q.stuck.value)
        assertTrue(logs.any { it.contains("link stuck") })
    }

    @Test
    fun `refused writes also count and one good write clears stuck`() = runTest {
        val q = queue()
        q.enqueue(Kind.STATUS, f(1), "a"); q.next(); q.onWriteResult(false)
        advanceTimeBy(WriteQueue.STUCK_AFTER_MS / 2)
        q.enqueue(Kind.STATUS, f(2), "b"); q.next(); q.onWriteResult(false)
        assertFalse(q.stuck.value) // half of STUCK_AFTER_MS since first failure
        advanceTimeBy(WriteQueue.STUCK_AFTER_MS / 2)
        q.enqueue(Kind.STATUS, f(3), "c"); q.next(); q.onWriteResult(false)
        assertTrue(q.stuck.value) // STUCK_AFTER_MS since first failure
        q.enqueue(Kind.STATUS, f(4), "d"); q.next(); q.onWriteResult(true)
        assertFalse(q.stuck.value)
    }

    @Test
    fun `a good write in between restarts the failure streak`() = runTest {
        val q = queue()
        q.enqueue(Kind.STATUS, f(1), "a"); q.next(); q.onWriteResult(false)
        advanceTimeBy(2_000)
        q.enqueue(Kind.STATUS, f(2), "b"); q.next(); q.onWriteResult(true)
        advanceTimeBy(2_000)
        q.enqueue(Kind.STATUS, f(3), "c"); q.next(); q.onWriteResult(false)
        assertFalse(q.stuck.value)
    }

    @Test
    fun `failed alert is retried then dropped after the attempt cap`() = runTest {
        val logs = mutableListOf<String>()
        val q = queue(logs)
        q.enqueue(Kind.ALERT, f(1), "identity")
        repeat(WriteQueue.ALERT_MAX_ATTEMPTS) {
            assertEquals("identity", q.next().note)
            q.onWriteResult(false)
        }
        assertTrue(logs.any { it.contains("failed ${WriteQueue.ALERT_MAX_ATTEMPTS} times, dropped") })
        q.enqueue(Kind.NAV, f(2), "nav")
        assertEquals("nav", q.next().note)
    }

    @Test
    fun `failed status or nav is not retried`() = runTest {
        val q = queue()
        q.enqueue(Kind.STATUS, f(1), "hb")
        q.next(); q.onWriteResult(false)
        q.enqueue(Kind.NAV, f(2), "nav")
        assertEquals("nav", q.next().note)
    }

    @Test
    fun `discard frees the slot without a verdict`() = runTest {
        val q = queue()
        q.enqueue(Kind.STATUS, f(1), "a"); q.next(); q.discard()
        q.enqueue(Kind.STATUS, f(2), "b")
        assertEquals("b", q.next().note)
        assertFalse(q.stuck.value)
    }
}
