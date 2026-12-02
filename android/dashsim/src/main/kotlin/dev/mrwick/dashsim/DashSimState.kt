package dev.mrwick.dashsim

import kotlinx.coroutines.flow.MutableStateFlow

/** One write received on 0xFFF1. */
data class Received(val atMs: Long, val type: String, val decoded: String, val hex: String)

data class UiState(
    val running: Boolean = false,
    val advertising: Boolean = false,
    val clients: List<String> = emptyList(),
    val subscribed: Boolean = false,
    val keyedOff: Boolean = false,
    val dropout: Boolean = false,
    val silence: Boolean = false,
    val multiplier: Int = 1,
    val sent: Int = 0,
    val received: List<Received> = emptyList(),
    val error: String? = null,
)

/** Process-wide state shared by [DashService] (writer) and the UI (reader). */
object DashSimState {
    val ui = MutableStateFlow(UiState())

    /** Set while the service runs; the UI calls its control methods. */
    @Volatile
    var server: DashServer? = null
}
