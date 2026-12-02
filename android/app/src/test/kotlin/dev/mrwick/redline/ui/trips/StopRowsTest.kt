package dev.mrwick.redline.ui.trips

import dev.mrwick.redline.data.RideStopEntity
import dev.mrwick.redline.data.StopKind
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class StopRowsTest {
    private val fmt = stopTimeFormat().apply { timeZone = TimeZone.getTimeZone("UTC") }
    private val noon = 12 * 3_600_000L   // 12:00 UTC on 1970-01-01

    private fun stop(startMin: Long, endMin: Long?, kind: String) = RideStopEntity(
        rideId = 1,
        startedAtMillis = noon + startMin * 60_000,
        endedAtMillis = endMin?.let { noon + it * 60_000 },
        lat = null,
        lng = null,
        kind = kind,
    )

    @Test fun durationText() {
        assertEquals("45 s", formatStopDuration(45_000))
        assertEquals("8 min", formatStopDuration(8 * 60_000))
        assertEquals("1 h", formatStopDuration(60 * 60_000))
        assertEquals("1 h 10 min", formatStopDuration(70 * 60_000))
    }

    @Test fun keyOffRow() {
        assertEquals("12:05–12:13 · 8 min · Key off", stopRowText(stop(5, 13, StopKind.KEY_OFF), fmt))
    }

    @Test fun idleRow() {
        assertEquals("12:00–12:06 · 6 min · Stopped", stopRowText(stop(0, 6, StopKind.IDLE), fmt))
    }

    @Test fun openStopRow() {
        assertEquals("12:05– · ongoing · Key off", stopRowText(stop(5, null, StopKind.KEY_OFF), fmt))
    }
}
