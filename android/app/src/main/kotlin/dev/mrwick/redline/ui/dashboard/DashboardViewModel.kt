package dev.mrwick.redline.ui.dashboard

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.mrwick.redline.analytics.MileageAnalytics
import dev.mrwick.redline.analytics.RangeModel
import dev.mrwick.redline.analytics.RangeTracker
import dev.mrwick.redline.app.AppGraph
import dev.mrwick.redline.data.FuelStore
import dev.mrwick.redline.data.GixxerDatabase
import dev.mrwick.redline.protocol.TelemetryFrame
import dev.mrwick.redline.telemetry.TelemetryRepository
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** ViewModel for [DashboardScreen]; exposes the latest a537 telemetry + rolling history + range model. */
class DashboardViewModel(app: Application) : AndroidViewModel(app) {

    private val fuelStore = FuelStore(GixxerDatabase.get(app).fuelFillDao())

    /** Most recent telemetry frame from the bike, or null until the first a537 arrives. */
    val telemetry: StateFlow<TelemetryFrame?> = TelemetryRepository.latest

    /** Rolling window of recent telemetry frames (see TelemetryRepository.history). */
    val history: StateFlow<List<TelemetryFrame>> = TelemetryRepository.history

    /** Range from the shared [RangeModel]; null until the first valid fuel frame. */
    val range: StateFlow<RangeModel.Estimate?> = RangeTracker.estimate

    init {
        // Full-to-full km/L from the fuel log is the km-per-bar prior until the model has learned segments.
        viewModelScope.launch {
            combine(fuelStore.observe(), AppGraph.settings(app).fuelCapacityL) { fills, cap ->
                MileageAnalytics.averageKmPerL(fills) to cap
            }.collect { (kmPerL, cap) -> RangeTracker.setFuelLog(kmPerL, cap) }
        }
    }
}
