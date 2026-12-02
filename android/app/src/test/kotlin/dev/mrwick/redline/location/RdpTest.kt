package dev.mrwick.redline.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.math.PI

/** Pure-JVM tests for [Rdp] thinning at the default 5 m tolerance. */
class RdpTest {

    private val lat0 = 12.0
    private val lng0 = 76.0

    /** Latitude offset in degrees for [m] metres north. */
    private fun north(m: Double) = m / 6_371_008.8 * 180 / PI

    /** Points at lng steps of ~10 m, each offset north by [offsetsM]. */
    private fun track(vararg offsetsM: Double): List<Pair<Double, Double>> =
        offsetsM.mapIndexed { i, off -> (lat0 + north(off)) to (lng0 + i * 10.0 / 111_195.0) }

    private fun thin(points: List<Pair<Double, Double>>) =
        Rdp.thin(points, lat = { it.first }, lng = { it.second })

    @Test fun twoOrFewerPointsReturnedUnchanged() {
        val one = track(0.0)
        val two = track(0.0, 100.0)
        assertSame(one, thin(one))
        assertSame(two, thin(two))
    }

    @Test fun straightLineCollapsesToEndpoints() {
        val line = track(0.0, 0.0, 0.0, 0.0, 0.0)
        val out = thin(line)
        assertEquals(listOf(line.first(), line.last()), out)
    }

    @Test fun pointWithin5mOfLineIsDropped() {
        val pts = track(0.0, 3.0, 0.0)
        assertEquals(2, thin(pts).size)
    }

    @Test fun pointBeyond5mOfLineIsKept() {
        val pts = track(0.0, 10.0, 0.0)
        val out = thin(pts)
        assertEquals(3, out.size)
        assertSame(pts[1], out[1])
    }

    @Test fun firstAndLastAlwaysKept() {
        val pts = track(0.0, 1.0, 2.0, 1.0, 0.0)
        val out = thin(pts)
        assertSame(pts.first(), out.first())
        assertSame(pts.last(), out.last())
    }

    @Test fun keepsOrderOfSurvivors() {
        val pts = track(0.0, 20.0, 0.0, 30.0, 0.0)
        val out = thin(pts)
        val idx = out.map { pts.indexOf(it) }
        assertEquals(idx.sorted(), idx)
    }
}
