package dev.mrwick.redline.ui.trips

import dev.mrwick.redline.data.RideStopEntity
import dev.mrwick.redline.data.StopKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Short duration text: "45 s", "8 min", "1 h 10 min". */
internal fun formatStopDuration(ms: Long): String {
    val totalMin = ms / 60_000
    return when {
        ms < 60_000 -> "${ms / 1_000} s"
        totalMin < 60 -> "$totalMin min"
        totalMin % 60 == 0L -> "${totalMin / 60} h"
        else -> "${totalMin / 60} h ${totalMin % 60} min"
    }
}

/**
 * One row of the stops list: "12:05–12:13 · 8 min · Key off". An open stop (no end time) shows
 * "12:05– · ongoing". [timeFmt] is injected so tests can pin the time zone.
 */
internal fun stopRowText(stop: RideStopEntity, timeFmt: SimpleDateFormat): String {
    val kind = if (stop.kind == StopKind.IDLE) "Stopped" else "Key off"
    val start = timeFmt.format(Date(stop.startedAtMillis))
    val end = stop.endedAtMillis ?: return "$start– · ongoing · $kind"
    return "$start–${timeFmt.format(Date(end))} · ${formatStopDuration(end - stop.startedAtMillis)} · $kind"
}

internal fun stopTimeFormat(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.US)
