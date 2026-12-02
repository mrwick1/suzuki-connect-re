package dev.mrwick.redline.ui.active

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveRideStateTest {
    private fun ActiveRideState.run(speed: Int, ticks: Int) = repeat(ticks) { tick(speed) }

    @Test fun activatesAfterThreeTicksAboveThreshold() {
        val s = ActiveRideState()
        s.run(30, 2); assertFalse(s.isActive)
        s.run(30, 1); assertTrue(s.isActive)
    }

    @Test fun dismissStaysSuppressedWhileStillMoving() {
        val s = ActiveRideState()
        s.run(30, 3); assertTrue(s.isActive)
        s.dismiss()
        s.run(30, 60)
        assertFalse(s.isActive)
    }

    @Test fun dismissClearsAfterIdleWindowThenNextRideActivates() {
        val s = ActiveRideState()
        s.run(30, 3); s.dismiss()
        s.run(0, 29); s.run(30, 10)   // idle too short: still suppressed
        assertFalse(s.isActive)
        s.run(0, 30)                  // full 30 s idle window
        s.run(30, 3)
        assertTrue(s.isActive)
    }

    @Test fun deactivatesAfterIdleWindow() {
        val s = ActiveRideState()
        s.run(30, 3); s.run(0, 30)
        assertFalse(s.isActive)
    }
}
