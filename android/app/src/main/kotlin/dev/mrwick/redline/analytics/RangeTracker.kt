package dev.mrwick.redline.analytics

import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.telemetry.TelemetryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Process-wide holder of the [RangeModel]. [start] feeds it from
 * [TelemetryRepository.latest] and persists learned km-per-bar in [Settings].
 * Idle slot and dashboard read [estimate].
 */
object RangeTracker {
    private val _estimate = MutableStateFlow<RangeModel.Estimate?>(null)
    val estimate: StateFlow<RangeModel.Estimate?> = _estimate.asStateFlow()

    private var model: RangeModel? = null
    private var job: Job? = null
    private var kmPerL: Double? = null
    private var capacityL: Double? = null

    /** Set the fuel-log prior; see [RangeModel.setFuelLog]. Safe before or after [start]. */
    @Synchronized
    fun setFuelLog(kmPerL: Double?, capacityL: Double?) {
        this.kmPerL = kmPerL
        this.capacityL = capacityL
        model?.let {
            it.setFuelLog(kmPerL, capacityL)
            _estimate.value = it.estimate()
        }
    }

    @Synchronized
    fun start(scope: CoroutineScope, settings: Settings, clock: () -> Long = System::currentTimeMillis) {
        // The service scope dies with the service; a restart in the same process must collect again.
        if (job?.isActive == true) return
        job = scope.launch {
            val m = RangeModel(clock, settings.rangeSegments.first())
            synchronized(this@RangeTracker) {
                m.setFuelLog(kmPerL, capacityL)
                model = m
            }
            var persisted = m.segments()
            TelemetryRepository.latest.collect { frame ->
                if (frame == null) return@collect
                _estimate.value = m.onFrame(frame.odometerKm, frame.fuelBars)
                val now = m.segments()
                if (now != persisted) {
                    persisted = now
                    settings.setRangeSegments(now)
                }
            }
        }
    }
}
