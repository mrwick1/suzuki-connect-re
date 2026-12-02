package dev.mrwick.redline.ble.bridge

import dev.mrwick.redline.ble.BleClient
import dev.mrwick.redline.ble.ConnectionState
import dev.mrwick.redline.ble.FrameWriter
import dev.mrwick.redline.data.Greetings
import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.location.LastParkedTracker
import dev.mrwick.redline.nav.WelcomeFrame
import dev.mrwick.redline.protocol.IdentityFrame
import dev.mrwick.redline.system.DndController
import dev.mrwick.redline.telemetry.RideLogger
import dev.mrwick.redline.util.AppLog
import dev.mrwick.redline.weather.WeatherCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Reacts to bike-link transitions: identity + welcome + DND on Ready; ride end, last-parked
 * snapshot and DND restore on disconnect; weather pause while the bike is away; and the
 * paired-bike MAC observer that drives [BleClient.connect] / [BleClient.disconnect].
 */
class LinkLifecycle(
    private val settings: Settings,
    private val greetings: Greetings,
    private val bleClient: BleClient,
    private val frameWriter: FrameWriter,
    private val weatherCache: WeatherCache,
    private val dnd: DndController,
    private val rideLogger: RideLogger,
    private val lastParked: LastParkedTracker,
) {
    private val tag = BRIDGE_TAG

    /**
     * On Ready: send identity, fire one-shot welcome frame, flip DND.
     * On Disconnected: restore the user's previous DND filter.
     *
     * "Fresh" is defined as: this Ready transition wasn't immediately preceded
     * by another Ready (i.e. it's not a no-op re-emission). We treat every
     * Idle->...->Ready cycle as fresh; the auto-reconnect path also passes
     * through Disconnected/Connecting on the way back, so we'd consider those
     * fresh too. ASSUMED: this is acceptable — rider sees a "Hi" once per
     * bike-key-on event, which is the intended UX, not "only on first-ever".
     */
    fun startTransitions(scope: CoroutineScope) {
        scope.launch {
            var lastWasReady = false
            bleClient.state.collect { state ->
                when (state) {
                    is ConnectionState.Ready -> {
                        val isFresh = !lastWasReady
                        lastWasReady = true

                        val name = settings.riderName.first()
                        val identity = IdentityFrame(name = name, isFresh = isFresh).encode()
                        frameWriter.enqueue(
                            FrameWriter.Entry(FrameWriter.Priority.URGENT, identity, "identity"),
                        )

                        if (isFresh) {
                            // Welcome a531 — pick a random user-defined greeting
                            // (with {name} substitution). NavMux supersedes on
                            // the next tick.
                            val (wcode, tbyte) = weatherCache.currentEncoded()
                            val pool = greetings.list.first()
                            val welcome = WelcomeFrame.buildRandom(
                                name = name,
                                greetings = pool,
                                tempCelsius = tempFromByte(tbyte),
                                suzukiWeatherCode = wcode,
                            ).encode()
                            frameWriter.enqueue(
                                FrameWriter.Entry(FrameWriter.Priority.URGENT, welcome, "welcome"),
                            )

                            if (settings.autoDndOnConnect.first()) dnd.activate()
                        }
                    }

                    is ConnectionState.Disconnected,
                    is ConnectionState.Failed,
                    -> {
                        lastWasReady = false
                        dnd.restore()
                        // End any active ride; the watchdog would catch this in
                        // <= 10 min, but ending immediately on disconnect gives
                        // cleaner per-key-on ride boundaries.
                        rideLogger.endRide()
                        // Snapshot phone GPS as the bike's likely parking spot.
                        // Rider can later see "Bike was last parked here" on Home.
                        scope.launch { lastParked.snapshotOnDisconnect() }
                    }

                    ConnectionState.Idle,
                    ConnectionState.Connecting,
                    ConnectionState.Discovering,
                    -> { /* no-op */ }
                }
            }
        }
    }

    /**
     * PERF: extended-disconnect weather pause. If the bike hasn't been Ready
     * for 24h, the user almost certainly isn't riding and the cluster isn't
     * looking at the cached forecast — stop the 30-min open-meteo poll
     * entirely. Resume immediately on the next Ready transition so the
     * welcome frame still has a fresh value.
     * ASSUMED: 24h is the right idle window — long enough to skip overnight
     * and "left phone at desk" gaps, short enough that the first ride of
     * the next day still gets a fresh forecast within the first poll cycle.
     */
    fun startWeatherPause(scope: CoroutineScope) {
        scope.launch {
            val idlePauseMs = 24 * 60 * 60 * 1000L
            var pauseJob: Job? = null
            bleClient.state.collect { state ->
                if (state is ConnectionState.Ready) {
                    pauseJob?.cancel()
                    pauseJob = null
                    weatherCache.resume()
                } else if (pauseJob == null) {
                    pauseJob = launch {
                        delay(idlePauseMs)
                        if (bleClient.state.value !is ConnectionState.Ready) {
                            weatherCache.pause()
                        }
                    }
                }
            }
        }
    }

    /**
     * Observe paired-bike MAC. Reconnect whenever the user picks a (different) bike
     * from the pair wizard, or disconnect if they clear it. Previously this only
     * read .first() once at onCreate, so a fresh pair while the service was already
     * running was silently ignored — the MAC was saved to DataStore but nothing
     * ever connected, and the pair screen looked like a no-op to the user.
     * Also mirrors BleClient state transitions to AppLog so the user can see the
     * full connect lifecycle in the Diagnostics screen even when off-tether from adb.
     */
    fun startBikeConnection(scope: CoroutineScope) {
        scope.launch {
            settings.bikeMac.distinctUntilChanged().collect { mac ->
                if (mac != null) {
                    AppLog.i(tag, "bikeMac=$mac → bleClient.connect()")
                    bleClient.connect(mac)
                } else {
                    AppLog.i(tag, "bikeMac cleared → bleClient.disconnect()")
                    bleClient.disconnect()
                }
            }
        }
        scope.launch {
            // StateFlow already deduplicates so no distinctUntilChanged() needed.
            bleClient.state.collect { s ->
                AppLog.i(tag, "ConnectionState → $s")
            }
        }
    }
}
