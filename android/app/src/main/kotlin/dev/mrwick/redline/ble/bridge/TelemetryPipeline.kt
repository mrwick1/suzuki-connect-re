package dev.mrwick.redline.ble.bridge

import dev.mrwick.redline.app.AppEvent
import dev.mrwick.redline.app.AppEvents
import dev.mrwick.redline.analytics.RangeTracker
import dev.mrwick.redline.app.AppGraph
import dev.mrwick.redline.ble.BleClient
import dev.mrwick.redline.ble.FrameEvent
import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.protocol.TelemetryFrame
import dev.mrwick.redline.protocol.decodeFrame
import dev.mrwick.redline.telemetry.DemoTelemetrySource
import dev.mrwick.redline.telemetry.TelemetryRepository
import dev.mrwick.redline.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** RX notify bytes -> decode -> [TelemetryRepository], demo-mode switch, last-telemetry persistence. */
class TelemetryPipeline(
    private val settings: Settings,
    private val bleClient: BleClient,
    private val demoSource: DemoTelemetrySource,
) {
    private val tag = BRIDGE_TAG

    /**
     * Demo mode: when ON, synthesise a fake a537 stream so the Dashboard /
     * Trips screens work without a bike. When OFF, stop the source — real
     * BLE telemetry (if any) takes over via [startRx].
     */
    fun startDemoSwitch(scope: CoroutineScope) {
        scope.launch {
            settings.demoMode.distinctUntilChanged().collect { on ->
                if (on) demoSource.start(scope) else demoSource.stop()
            }
        }
    }

    /** Telemetry sink: every notify byte[] -> try-decode -> TelemetryRepository */
    fun startRx(scope: CoroutineScope) {
        scope.launch {
            bleClient.notifications.collect { bytes ->
                AppGraph.frameStream.emit(FrameEvent(FrameEvent.Direction.RX, bytes))
                // Diag-log every notify so the user can see if real bike telemetry is
                // arriving (vs demo source). Log just the type byte + size to keep it
                // skim-friendly in the Diagnostics screen.
                val typeHex = if (bytes.size >= 2) "0x${"%02x".format(bytes[1].toInt() and 0xFF)}" else "??"
                AppLog.i(tag, "RX notify type=$typeHex size=${bytes.size}")
                // Real-bike-beats-demo: if an a537 arrives while demo is still ON,
                // flip demo off so the Dashboard stops mixing synthetic and real
                // values. We re-check demoMode every a537 (not once-per-session) so
                // a manual re-enable while connected gets overridden by the next
                // real frame — by design, see task spec.
                if (bytes.size >= 2 && (bytes[1].toInt() and 0xFF) == 0x37 && settings.demoMode.first()) {
                    settings.setDemoMode(false)
                    AppLog.i(tag, "auto-disabled Demo mode — first real a537 received")
                    AppEvents.emit(AppEvent.DemoModeAutoDisabled)
                }
                try {
                    val frame = decodeFrame(bytes)
                    if (frame is TelemetryFrame) TelemetryRepository.update(frame)
                } catch (t: Throwable) {
                    // Don't swallow silently: an undecoded notify may be a new/unknown
                    // bike frame type worth investigating (project rule — absence of
                    // evidence is not evidence of absence). Log type + size + reason.
                    AppLog.w(tag, "RX decode failed type=$typeHex size=${bytes.size}: ${t.message}")
                }
            }
        }
    }

    /**
     * Persist a last-telemetry snapshot (odo / bars) so the Home fuel
     * estimate works while the bike is disconnected. Throttled to odometer
     * changes - the odo advances ~once/km, so this writes a few times/min at
     * most, not at the 1 Hz telemetry cadence.
     */
    fun startPersistence(scope: CoroutineScope) {
        RangeTracker.start(scope, settings)
        scope.launch {
            var lastPersistedOdo = -1
            TelemetryRepository.latest.collect { frame ->
                if (frame == null) return@collect
                if (frame.odometerKm != lastPersistedOdo) {
                    lastPersistedOdo = frame.odometerKm
                    settings.setLastTelemetry(
                        odometerKm = frame.odometerKm,
                        fuelBars = frame.fuelBars,
                    )
                }
            }
        }
    }
}
