package dev.mrwick.redline.ble.bridge

import android.util.Log
import dev.mrwick.redline.app.AppGraph
import dev.mrwick.redline.ble.BleClient
import dev.mrwick.redline.ble.ConnectionState
import dev.mrwick.redline.ble.FrameEvent
import dev.mrwick.redline.ble.HeartbeatLoop
import dev.mrwick.redline.ble.link.WriteQueue
import dev.mrwick.redline.nav.NavMux
import dev.mrwick.redline.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Producers (heartbeat, nav) -> [WriteQueue] -> BLE write drain. */
class FramePumps(
    private val bleClient: BleClient,
    private val frameWriter: WriteQueue,
    private val heartbeatLoop: HeartbeatLoop,
    private val navMux: NavMux,
) {
    private val tag = BRIDGE_TAG

    /** Launch heartbeat producer, nav producer and writer drain, in that order. */
    fun start(scope: CoroutineScope) {
        // Heartbeat producer -> writer queue.
        // PERF (battery): fully idle-gate. The old code ran HeartbeatLoop at 1 Hz
        // unconditionally and only dropped frames at enqueue, so it kept building a
        // frame (phone-battery + weather reads) every second 24/7 even with no bike
        // paired. Now we suspend on the state flow until Ready — zero wakeups /
        // zero reads while disconnected — then beat at 1 Hz; the next Ready re-arms.
        scope.launch {
            while (isActive) {
                bleClient.state.first { it is ConnectionState.Ready }
                val bytes = heartbeatLoop.buildFrame().encode()
                frameWriter.enqueue(WriteQueue.Kind.STATUS, bytes, "hb")
                delay(HeartbeatLoop.HEARTBEAT_INTERVAL_MS)
            }
        }

        // Nav producer -> writer queue (only when changed; distinctUntilChanged below)
        // PERF: gate the BLE write on Ready — NavMux keeps producing (idle clock
        // ticks forward locally), but we don't push to the radio when the link
        // can't deliver.
        // UX: always publish to FrameStream as a preview-TX event so the in-app
        // cluster preview / Inspector see what we WOULD send even when no bike
        // is connected. Without this the preview is silent on first launch
        // before pairing, which looks broken.
        scope.launch {
            Log.i(tag, "nav producer collector starting")
            navMux.frame.distinctUntilChanged().collect { nav ->
                val bytes = nav.encode()
                val ready = bleClient.state.value is ConnectionState.Ready
                Log.i(tag, "nav frame: maneuver=${nav.maneuverId} dist=${nav.distNext}${nav.distNextUnit} ready=$ready")
                if (ready) {
                    frameWriter.enqueue(WriteQueue.Kind.NAV, bytes, "nav")
                } else {
                    AppGraph.frameStream.emit(
                        FrameEvent(FrameEvent.Direction.TX, bytes, note = "nav-preview"),
                    )
                }
            }
        }

        // Writer drain: forever take + send via BleClient.write
        // PERF: when the link isn't Ready, back off 100 ms before retrying so a
        // queue full of stale frames doesn't busy-loop hammering bleClient.write
        // (which returns false fast). Producers above are also gated, so this
        // mostly catches in-flight frames enqueued just before a disconnect.
        scope.launch {
            while (true) {
                val entry = frameWriter.next()
                if (bleClient.state.value !is ConnectionState.Ready) {
                    // Hold the dequeued entry *locally* until Ready rather than
                    // re-enqueueing it: re-enqueue would re-run NAV dedup and could
                    // reorder this URGENT frame behind newer ones. Wait out brief
                    // non-Ready windows, but give up after a bound so a permanently
                    // down link doesn't wedge the drain — a stale frame is worthless
                    // once the link returns (identity is re-sent fresh on each Ready).
                    var waitedMs = 0
                    while (bleClient.state.value !is ConnectionState.Ready && waitedMs < 3_000) {
                        delay(100); waitedMs += 100
                    }
                    if (bleClient.state.value !is ConnectionState.Ready) {
                        AppLog.d(tag, "writer: dropping stale ${entry.note} (link not Ready after ${waitedMs}ms)")
                        frameWriter.discard()
                        continue
                    }
                }
                val ok = withTimeoutOrNull(WriteQueue.WRITE_TIMEOUT_MS) { bleClient.write(entry.frame) } ?: false
                frameWriter.onWriteResult(ok)
                AppGraph.frameStream.emit(FrameEvent(FrameEvent.Direction.TX, entry.frame, note = entry.note))
                if (!ok) AppLog.w(tag, "writer: write failed for ${entry.note} (type=0x${"%02x".format(entry.frame[1].toInt() and 0xFF)})")
                else AppLog.i(tag, "writer: TX ${entry.note} type=0x${"%02x".format(entry.frame[1].toInt() and 0xFF)}")
            }
        }

        // Writes refused or timing out for STUCK_AFTER_MS: the link is dead. Drop it and let the policy reconnect.
        scope.launch {
            frameWriter.stuck.filter { it }.collect {
                bleClient.reconnect("writes failing for ${WriteQueue.STUCK_AFTER_MS}ms")
                frameWriter.reset()
            }
        }
    }
}
