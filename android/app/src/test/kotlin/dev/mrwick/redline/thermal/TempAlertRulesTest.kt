package dev.mrwick.redline.thermal

import org.junit.Assert.assertEquals
import org.junit.Test

class TempAlertRulesTest {
    private var now = 1_000_000L
    private val rules = TempAlertRules(warmC = 60, hotC = 110) { now }

    private fun sample(t: Int?, advanceMs: Long = 1_000L) = rules.onSample(t).also { now += advanceMs }

    @Test fun `below warm sends nothing`() {
        assertEquals(emptyList<TempAlert>(), sample(30))
        assertEquals(emptyList<TempAlert>(), sample(59))
    }

    @Test fun `warmed up fires once per ride`() {
        assertEquals(listOf(TempAlert.WARMED_UP), sample(60))
        assertEquals(emptyList<TempAlert>(), sample(80))
        assertEquals(emptyList<TempAlert>(), sample(50))
        assertEquals(emptyList<TempAlert>(), sample(70))
    }

    @Test fun `hot fires at threshold and repeats every 5 min`() {
        assertEquals(listOf(TempAlert.WARMED_UP, TempAlert.ENGINE_HOT), sample(110, TempAlertRules.HOT_REPEAT_MS - 1))
        assertEquals(emptyList<TempAlert>(), sample(115, 1))
        assertEquals(listOf(TempAlert.ENGINE_HOT), sample(115, TempAlertRules.HOT_REPEAT_MS))
        assertEquals(listOf(TempAlert.ENGINE_HOT), sample(120))
    }

    @Test fun `hot rearms only after a drop of 5 below`() {
        sample(110)
        assertEquals(emptyList<TempAlert>(), sample(106)) // not low enough to re-arm
        assertEquals(emptyList<TempAlert>(), sample(110)) // same hot spell, repeat timer not due
        assertEquals(emptyList<TempAlert>(), sample(105)) // 5 below: re-arms
        assertEquals(listOf(TempAlert.ENGINE_HOT), sample(110))
    }

    @Test fun `null samples are ignored`() {
        assertEquals(emptyList<TempAlert>(), sample(null))
        assertEquals(listOf(TempAlert.WARMED_UP), sample(65))
        assertEquals(emptyList<TempAlert>(), sample(null))
    }

    @Test fun `null samples do not stretch the ride gap`() {
        sample(70, advanceMs = 0)
        now += TempAlertRules.RIDE_GAP_MS
        assertEquals(emptyList<TempAlert>(), sample(null, advanceMs = 0))
        assertEquals(emptyList<TempAlert>(), sample(70)) // gap equals limit: still same ride
    }

    @Test fun `endRide resets warm and hot`() {
        sample(115)
        rules.endRide()
        assertEquals(listOf(TempAlert.WARMED_UP, TempAlert.ENGINE_HOT), sample(115))
    }

    @Test fun `long sample gap starts a new ride`() {
        sample(70)
        now += TempAlertRules.RIDE_GAP_MS + 1
        assertEquals(listOf(TempAlert.WARMED_UP), sample(70))
    }
}
