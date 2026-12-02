package dev.mrwick.redline.thermal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One engine temperature sample. */
data class TempSample(val atMs: Long, val tempC: Int)

/** Rolling [WINDOW_MS] window of engine temperature samples for the dashboard chart. */
object TempHistory {
    const val WINDOW_MS = 30 * 60_000L

    private val _samples = MutableStateFlow<List<TempSample>>(emptyList())
    val samples: StateFlow<List<TempSample>> = _samples.asStateFlow()

    /** Adds a sample and drops samples older than [WINDOW_MS]. Null temps are ignored. */
    fun add(nowMs: Long, tempC: Int?) {
        if (tempC == null) return
        _samples.value = (_samples.value + TempSample(nowMs, tempC)).filter { nowMs - it.atMs <= WINDOW_MS }
    }
}
