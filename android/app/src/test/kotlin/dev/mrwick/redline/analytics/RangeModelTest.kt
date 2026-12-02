package dev.mrwick.redline.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for [RangeModel]. Injected clock, no Android. */
class RangeModelTest {
    private var now = 0L
    private fun model(seed: List<Double> = emptyList()) = RangeModel({ now }, seed)

    /** Feed [bars] for [n] frames at [odo]; advances the clock 1 s per frame. */
    private fun RangeModel.feed(odo: Int, bars: Int?, n: Int = 3): RangeModel.Estimate? {
        var e: RangeModel.Estimate? = null
        repeat(n) { now += 1_000; e = onFrame(odo, bars) }
        return e
    }

    @Test fun noFramesNoEstimate() {
        assertNull(model().estimate())
    }

    @Test fun firstFrameUsesDefaultAndIsUnanchored() {
        val e = model().feed(1000, 4, 1)!!
        assertEquals(4, e.bars)
        assertFalse(e.anchored)
        assertFalse(e.kmPerBarLearned)
        assertEquals(4 * RangeModel.DEFAULT_KM_PER_BAR, e.rangeKm!!, 1e-9)
    }

    @Test fun steadyRideLearnsKmPerBarAndCountsDownByOdometer() {
        val m = model()
        m.feed(1000, 6)
        m.feed(1010, 5)             // anchor at 1010, no segment yet (came from a refill state)
        assertTrue(m.estimate()!!.anchored)
        m.feed(1050, 4)             // segment 40
        m.feed(1100, 3)             // segment 50
        val e = m.feed(1110, 3)!!
        assertEquals(listOf(40.0, 50.0), m.segments())
        assertTrue(e.kmPerBarLearned)
        assertEquals(45.0, e.kmPerBar, 1e-9)            // median of 40, 50
        assertEquals(3 * 45.0 - 10.0, e.rangeKm!!, 1e-9) // 10 km since anchor at 1100
        assertFalse(e.mismatch)
    }

    @Test fun defaultUntilTwoSegments() {
        val m = model()
        m.feed(1000, 5, 1)
        m.feed(1010, 4)
        m.feed(1050, 3)             // 1 segment: 40
        val e = m.estimate()!!
        assertEquals(listOf(40.0), m.segments())
        assertFalse(e.kmPerBarLearned)
        assertEquals(RangeModel.DEFAULT_KM_PER_BAR, e.kmPerBar, 1e-9)
    }

    @Test fun anchorIsOdometerOfFirstConfirmingFrame() {
        val m = model()
        m.feed(1000, 5, 1)
        now += 1000; m.onFrame(1003, 4)
        now += 1000; m.onFrame(1004, 4)
        now += 1000; val e = m.onFrame(1005, 4)!!
        assertEquals(4, e.bars)
        assertEquals(4 * 50.0 - 2.0, e.rangeKm!!, 1e-9) // anchor 1003, odo 1005
    }

    @Test fun flickerNeverCommits() {
        val m = model()
        m.feed(1000, 5, 1)
        repeat(4) {
            m.feed(1001, 4, 2)
            m.feed(1001, 5, 1)
        }
        assertEquals(5, m.estimate()!!.bars)
        assertFalse(m.estimate()!!.anchored)
    }

    @Test fun nullBarsBreakPendingRun() {
        val m = model()
        m.feed(1000, 5, 1)
        m.feed(1001, 4, 2)
        m.feed(1001, null, 1)
        m.feed(1001, 4, 1)
        assertEquals(5, m.estimate()!!.bars)
    }

    @Test fun frameGapBreaksPendingRun() {
        val m = model()
        m.feed(1000, 5, 1)
        m.feed(1001, 4, 2)
        now += RangeModel.MAX_FRAME_GAP_MS + 1
        val e = m.onFrame(1001, 4)!!
        assertEquals(5, e.bars)
    }

    @Test fun refillToFullResetsAnchorAndSkipsSegment() {
        val m = model()
        m.feed(1000, 3, 1)
        m.feed(1010, 2)
        m.feed(1050, 1)             // segment 40
        m.feed(1060, 6)             // refill to full
        val e = m.estimate()!!
        assertEquals(6, e.bars)
        assertFalse(e.anchored)
        m.feed(1100, 5)             // first drop after refill: not a clean segment
        assertEquals(listOf(40.0), m.segments())
        assertTrue(m.estimate()!!.anchored)
    }

    @Test fun partialRefillOfTwoBarsCounts() {
        val m = model()
        m.feed(1000, 3, 1)
        m.feed(1010, 2)
        m.feed(1060, 1)             // segment 50
        m.feed(1070, 3)             // +2 bars, not full: refill
        assertFalse(m.estimate()!!.anchored)
        m.feed(1100, 2)             // anchor again, no segment from the refill bar
        m.feed(1150, 1)             // segment 50
        assertEquals(listOf(50.0, 50.0), m.segments())
    }

    @Test fun singleBarRiseIsNotLearnedAcrossButUpdatesBars() {
        val m = model()
        m.feed(1000, 3, 1)
        m.feed(1010, 2)
        m.feed(1020, 3)             // +1, not full: gauge noise, anchor dropped
        val e = m.estimate()!!
        assertEquals(3, e.bars)
        assertFalse(e.anchored)
        m.feed(1060, 2)
        assertTrue(m.segments().isEmpty())
    }

    @Test fun mismatchFlaggedWhenRiddenMoreThanOneBarWithoutDrop() {
        val m = model()
        m.feed(1000, 4, 1)
        m.feed(1010, 3)             // anchor 1010, K = 50
        assertFalse(m.feed(1050, 3)!!.mismatch)   // 40 km = 0.8 bar
        assertTrue(m.feed(1070, 3)!!.mismatch)    // 60 km = 1.2 bars
        assertEquals(0.0 + 3 * 50.0 - 60.0, m.estimate()!!.rangeKm!!, 1e-9)
    }

    @Test fun rangeNeverNegative() {
        val m = model()
        m.feed(1000, 2, 1)
        m.feed(1010, 1)
        assertEquals(0.0, m.feed(1200, 1)!!.rangeKm!!, 0.0)
    }

    @Test fun fuelLogPriorUsedUntilLearned() {
        val m = model()
        m.setFuelLog(kmPerL = 40.0, capacityL = 12.0)
        val e = m.feed(1000, 6, 1)!!
        assertEquals(80.0, e.kmPerBar, 1e-9)    // 40 * 12 / 6
        m.setFuelLog(null, 12.0)
        assertEquals(RangeModel.DEFAULT_KM_PER_BAR, m.estimate()!!.kmPerBar, 1e-9)
    }

    @Test fun seededSegmentsAreUsedAndImplausibleOnesDropped() {
        val m = model(listOf(30.0, 0.2, 400.0, 50.0))
        assertEquals(listOf(30.0, 50.0), m.segments())
        val e = m.feed(1000, 2, 1)!!
        assertTrue(e.kmPerBarLearned)
        assertEquals(40.0, e.kmPerBar, 1e-9)
    }

    @Test fun keepsOnlyLastMaxSegments() {
        val m = model()
        m.feed(1000, 6, 1)
        var odo = 1000
        // 6 -> 5 anchors, then five clean one-bar steps
        odo += 10; m.feed(odo, 5)
        listOf(4, 3, 2, 1).forEach { b -> odo += 40; m.feed(odo, b) }
        odo += 40; m.feed(odo, 6)    // refill
        odo += 5; m.feed(odo, 5)
        listOf(4, 3, 2, 1).forEach { b -> odo += 30; m.feed(odo, b) }
        assertEquals(RangeModel.MAX_SEGMENTS, m.segments().size)
        assertEquals(30.0, m.segments().last(), 0.0)
        assertNotNull(m.estimate())
    }

    @Test fun odometerGoingBackwardsDropsAnchor() {
        val m = model()
        m.feed(1000, 4, 1)
        m.feed(1010, 3)
        m.feed(900, 3, 1)
        assertFalse(m.estimate()!!.anchored)
    }
}
