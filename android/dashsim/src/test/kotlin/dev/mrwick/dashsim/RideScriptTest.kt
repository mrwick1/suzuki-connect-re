package dev.mrwick.dashsim

import dev.mrwick.redline.protocol.BikeModel
import dev.mrwick.redline.protocol.isWellFormed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideScriptTest {

    private fun ride(multiplier: Int = 1) = RideScript(multiplier)

    @Test
    fun odometerNeverDecreases() {
        val r = ride(60)
        var last = r.frame().odometerKm
        repeat(2000) {
            r.advance(5_000)
            val odo = r.frame().odometerKm
            assertTrue("odo $odo < $last", odo >= last)
            last = odo
        }
        assertTrue("ride should have covered distance", last > 12_000)
    }

    @Test
    fun tripResetsOnlyOnDemand() {
        val r = ride(60)
        var last = 0.0
        repeat(100) {
            r.advance(5_000)
            val trip = r.frame().tripAKm
            assertTrue(trip >= last)
            last = trip
        }
        assertTrue(last > 0.0)
        val odoBefore = r.frame().odometerKm
        r.resetTrip()
        assertEquals(0.0, r.frame().tripAKm, 0.0)
        assertEquals(odoBefore, r.frame().odometerKm)
        r.advance(60_000)
        assertTrue(r.frame().tripAKm > 0.0)
    }

    @Test
    fun byte25RisesMonotonicallyDuringWarmUp() {
        val r = ride(60)
        var last = r.frame().raw!![25].toInt() and 0xFF
        assertTrue(last in 27..34)
        repeat(2000) {
            r.advance(5_000)
            val b = r.frame().raw!![25].toInt() and 0xFF
            assertTrue("byte25 $b < $last", b >= last)
            last = b
        }
        assertTrue("warm-up reaches about 100, got $last", last in 95..99)
    }

    @Test
    fun framesAreWellFormedWithFfPaddingInBytes26And27() {
        val r = ride(30)
        repeat(200) {
            r.advance(5_000)
            val raw = r.frame().raw!!
            assertTrue(isWellFormed(raw))
            assertEquals(0xFF, raw[26].toInt() and 0xFF)
            assertEquals(0xFF, raw[27].toInt() and 0xFF)
        }
    }

    @Test
    fun multiplierScalesTime() {
        val slow = ride(1).also { it.advance(5_000) }
        val fast = ride(60).also { it.advance(5_000) }
        assertEquals(5.0, slow.simSeconds, 1e-9)
        assertEquals(300.0, fast.simSeconds, 1e-9)
    }

    @Test
    fun multiplierIsClamped() {
        val r = ride()
        r.multiplier = 1000
        assertEquals(60, r.multiplier)
        r.multiplier = 0
        assertEquals(1, r.multiplier)
    }

    @Test
    fun simulatedBleNameParsesAsBm11() {
        val model = BikeModel.parse(DashServer.BLE_NAME)
        assertNotNull(model)
        assertEquals("BM11", model!!.modelCode)
    }
}
