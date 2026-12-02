package dev.mrwick.redline.location

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Ramer-Douglas-Peucker thinning of a GPS track.
 *
 * Points are projected to a local metre plane (equirectangular, centred on the
 * track's mean latitude). First and last points are always kept.
 */
object Rdp {

    /**
     * Max perpendicular distance a dropped point may have from the kept line.
     * hypothesis: 5 m is a design choice, not measured on this bike.
     */
    const val TOLERANCE_M = 5.0

    private const val EARTH_RADIUS_M = TrackFilter.EARTH_RADIUS_M

    /** Returns the kept points in their original order. Lists of 2 or fewer come back unchanged. */
    fun <T> thin(
        points: List<T>,
        lat: (T) -> Double,
        lng: (T) -> Double,
        toleranceM: Double = TOLERANCE_M,
    ): List<T> {
        val n = points.size
        if (n <= 2) return points
        val meanLatRad = points.sumOf { lat(it) } / n * PI / 180
        val kx = PI / 180 * cos(meanLatRad) * EARTH_RADIUS_M
        val ky = PI / 180 * EARTH_RADIUS_M
        val x = DoubleArray(n) { lng(points[it]) * kx }
        val y = DoubleArray(n) { lat(points[it]) * ky }

        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to n - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var maxD = 0.0
            var maxI = -1
            for (i in a + 1 until b) {
                val d = distanceToLine(x[i], y[i], x[a], y[a], x[b], y[b])
                if (d > maxD) {
                    maxD = d
                    maxI = i
                }
            }
            if (maxI != -1 && maxD > toleranceM) {
                keep[maxI] = true
                stack.addLast(a to maxI)
                stack.addLast(maxI to b)
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    /** Perpendicular distance from (px, py) to the line through (ax, ay) and (bx, by); point distance if a == b. */
    private fun distanceToLine(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        if (len == 0.0) return sqrt((px - ax) * (px - ax) + (py - ay) * (py - ay))
        return abs(dy * px - dx * py + bx * ay - by * ax) / len
    }
}
