package dev.mrwick.redline.thermal

import dev.mrwick.redline.app.AppGraph
import dev.mrwick.redline.ble.link.WriteQueue
import dev.mrwick.redline.dashtext.DashText
import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.protocol.SmsFrame
import dev.mrwick.redline.telemetry.TelemetryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Feeds live engine temperature to [TempAlertRules] and [TempHistory]; sends alerts as SMS frames. */
class TempAlertMonitor(private val settings: Settings) {

    fun start(scope: CoroutineScope) {
        scope.launch {
            var rules: TempAlertRules? = null
            var warm = 0
            var hot = 0
            TelemetryRepository.latest.collect { frame ->
                if (frame == null) {
                    rules?.endRide()
                    return@collect
                }
                TempHistory.add(System.currentTimeMillis(), frame.engineTempC)
                // Thresholds are read per sample so a settings change applies at once.
                val w = settings.engineWarmC.first()
                val h = settings.engineHotC.first()
                if (rules == null || w != warm || h != hot) {
                    warm = w
                    hot = h
                    rules = TempAlertRules(w, h) { System.currentTimeMillis() }
                }
                for (alert in rules!!.onSample(frame.engineTempC)) send(alert)
            }
        }
    }

    private fun send(alert: TempAlert) {
        val frame = SmsFrame(sender = DashText.fit(alert.text, SENDER_MAX)).encode()
        AppGraph.frameWriter?.enqueue(WriteQueue.Kind.ALERT, frame, "temp ${alert.name}")
    }

    private companion object {
        const val SENDER_MAX = 20
    }
}
