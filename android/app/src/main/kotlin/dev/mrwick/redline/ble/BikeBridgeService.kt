package dev.mrwick.redline.ble

import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dev.mrwick.redline.app.AppGraph
import dev.mrwick.redline.ble.bridge.BRIDGE_TAG
import dev.mrwick.redline.ble.bridge.CrashSosCoordinator
import dev.mrwick.redline.ble.bridge.DEFAULT_LATLNG
import dev.mrwick.redline.ble.bridge.FramePumps
import dev.mrwick.redline.ble.bridge.IdleScreenProducer
import dev.mrwick.redline.ble.bridge.LinkLifecycle
import dev.mrwick.redline.ble.bridge.ServiceNotifications
import dev.mrwick.redline.ble.bridge.TelemetryPipeline
import dev.mrwick.redline.ble.bridge.scheduleRestartAlarm
import dev.mrwick.redline.ble.link.WriteQueue
import dev.mrwick.redline.data.GixxerDatabase
import dev.mrwick.redline.data.Greetings
import dev.mrwick.redline.data.RideStore
import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.location.LastParkedTracker
import dev.mrwick.redline.location.RideLocationTracker
import dev.mrwick.redline.nav.IdleClockGenerator
// PARKED: Google Maps nav shelved — MapsNavSource no longer wired into NavMux.
// import dev.mrwick.redline.nav.MapsNavSource
import dev.mrwick.redline.nav.MapsNavSource
import dev.mrwick.redline.nav.NavMux
import dev.mrwick.redline.notifications.NowPlayingProvider
import dev.mrwick.redline.system.DndController
import dev.mrwick.redline.telemetry.DemoTelemetrySource
import dev.mrwick.redline.telemetry.PhoneState
import dev.mrwick.redline.telemetry.RideLogger
import dev.mrwick.redline.thermal.TempAlertMonitor
import dev.mrwick.redline.telemetry.TelemetryRepository
import dev.mrwick.redline.util.AppLog
import dev.mrwick.redline.weather.WeatherCache
import dev.mrwick.redline.weather.WeatherProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Foreground service holding the BLE link to the bike.
 * Composition root for the runtime graph: it builds the units in [dev.mrwick.redline.ble.bridge]
 * and starts them in a fixed order. The logic lives in those units.
 *
 * Launch rules (assumptions log A14):
 *   - Started by user-tap in MainActivity, or by BootCompletedReceiver if user enabled auto-start.
 *   - Once started, [BleClient]'s autoConnect=true handles bike key-on / disappearance.
 */
class BikeBridgeService : LifecycleService() {

    private val tag = BRIDGE_TAG
    /** False until onCreate has gone foreground and built its collaborators.
     *  Gates onDestroy so the graceful bail-out path never touches lateinit
     *  fields that were never constructed. */
    private var fullyStarted = false
    private val notifications = ServiceNotifications(this)
    private lateinit var bleClient: BleClient
    private lateinit var phoneState: PhoneState
    private lateinit var weatherCache: WeatherCache
    private lateinit var dnd: DndController
    private lateinit var rideLogger: RideLogger
    private val demoSource = DemoTelemetrySource()

    // PERF: fully decoupled from the hosting Activity's lifecycle so it survives MainActivity
    // going to background. onCreate goes foreground (NOTIFICATION_ID=1, CONNECTED_DEVICE);
    // onStartCommand returns START_STICKY. Every collaborator is built with applicationContext
    // (or this service); no Activity / Window / Composable reference is held.
    override fun onCreate() {
        super.onCreate()
        // Defense-in-depth: if we were started without the BLE runtime
        // permission (stale START_STICKY restart, an ungated caller, etc.),
        // going foreground as a connectedDevice service throws SecurityException
        // on Android 14+. Bail gracefully instead of crashing the process.
        if (!notifications.startForeground()) {
            AppLog.w(tag, "BLE permission absent — not going foreground; stopping service")
            stopSelf()
            return
        }
        fullyStarted = true

        val settings = Settings(applicationContext)
        val greetings = Greetings(applicationContext)
        bleClient = BleClient(applicationContext)

        // Keep the foreground notification text in sync with the connection lifecycle.
        notifications.start(lifecycleScope, bleClient.state)
        val frameWriter = WriteQueue({ SystemClock.elapsedRealtime() }, { AppLog.w(tag, it) })
        phoneState = PhoneState(applicationContext).also { it.start() }
        val idleClock = IdleClockGenerator()
        val nowPlayingProvider = NowPlayingProvider(applicationContext)
        dnd = DndController(applicationContext)
        val lastParked = LastParkedTracker(applicationContext)
        weatherCache = WeatherCache(
            provider = WeatherProvider(),
            latLngProvider = {
                val lat = settings.weatherLatitude.first()
                val lng = settings.weatherLongitude.first()
                if (lat != null && lng != null) lat to lng else DEFAULT_LATLNG
            },
        ).also { it.start(lifecycleScope) }

        val heartbeatLoop = HeartbeatLoop(
            phoneBatteryProvider = { phoneState.batteryPercent.value to phoneState.isCharging.value },
            signalBarsProvider = { phoneState.signalBars.value },
            // Default false → a533 SMS/Call bytes behave as before. The debug
            // toggles (DeveloperSettings) flip these live so we can characterize
            // the white "i" LED on-bike. Will be wired to real notification state
            // once the LED semantics are confirmed.
            smsPendingProvider = { AppGraph.debugSmsPending },
            callPendingProvider = { AppGraph.debugCallPending },
            weatherProvider = { weatherCache.currentEncoded() },
        )

        // Idle producer: nowPlaying poll + hot settings/range flows (see IdleScreenProducer).
        val idle = IdleScreenProducer(
            settings, nowPlayingProvider, weatherCache, idleClock,
            RideStore(GixxerDatabase.get(applicationContext).rideDao()),
            bleClient.state,
        )
        idle.start(lifecycleScope)

        // PARKED (2026-06-04): Google Maps navigation is shelved. The
        // notification-scrape -> guessed-Mappls-ID pipeline produced wrong
        // cluster arrows, so we feed NavMux a constant-null maps slot and it
        // always falls through to the idle clock (clock / weather / now-playing
        // are unaffected). To revive: pass `MapsNavSource.frame` here again and
        // re-enable the Maps branch in NotificationDispatcher. The planned
        // replacement drives nav from the Mappls Navigation SDK instead.
        val navMux = NavMux(kotlinx.coroutines.flow.flowOf(null), idle.frames)

        AppGraph.bleClient = bleClient
        AppGraph.frameWriter = frameWriter
        AppGraph.navMux = navMux

        // Ride persistence: TelemetryRepository.latest -> Room via RideLogger.
        // GPS track recording starts/stops with the ride; tracker no-ops without
        // ACCESS_FINE_LOCATION so it's safe to always wire here.
        val rideLocationTracker = RideLocationTracker(applicationContext)
        rideLogger = RideLogger(
            store = RideStore(GixxerDatabase.get(applicationContext).rideDao()),
            telemetry = TelemetryRepository.latest,
            locationTracker = rideLocationTracker,
            routeActive = MapsNavSource.frame.map { it != null },
            onRideEnded = { rideId -> AppGraph.publishLastFinishedRideId(rideId) },
        )
        rideLogger.attach(lifecycleScope)

        val telemetry = TelemetryPipeline(settings, bleClient, demoSource)
        telemetry.startDemoSwitch(lifecycleScope)

        CrashSosCoordinator(this, settings, rideLocationTracker).start(lifecycleScope)

        // Publish connection state to AppGraph for UI
        lifecycleScope.launch {
            bleClient.state.collect { AppGraph.publishConnectionState(it) }
        }

        // Publish Device Information Service snapshot once read by BleClient.
        lifecycleScope.launch {
            bleClient.bikeInfo.collect { info ->
                if (info != null) AppGraph.publishBikeInfo(info)
            }
        }

        telemetry.startRx(lifecycleScope)
        TempAlertMonitor(settings).start(lifecycleScope)

        val link = LinkLifecycle(settings, greetings, bleClient, frameWriter, weatherCache, dnd, rideLogger, lastParked)
        link.startTransitions(lifecycleScope)
        telemetry.startPersistence(lifecycleScope)
        link.startWeatherPause(lifecycleScope)

        FramePumps(bleClient, frameWriter, heartbeatLoop, navMux).start(lifecycleScope)

        link.startBikeConnection(lifecycleScope)
        PresenceHub.attach(this, lifecycleScope, bleClient, settings)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // PERF/reliability: START_STICKY tells the OS to re-create this service
        // with a null intent if it gets killed for memory. `onCreate` above is
        // safe to re-run on a fresh process — every collaborator is freshly
        // constructed there, no static singletons hold stale references (the
        // only cross-process state is on-disk DataStore / Room, and AppGraph
        // mutable refs which are re-published on each onCreate).
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        scheduleRestartAlarm(this, BikeBridgeService::class.java)
    }

    override fun onDestroy() {
        if (!fullyStarted) {
            // We bailed in onCreate before constructing collaborators; touching
            // the lateinit fields below would itself crash. Nothing to tear down.
            super.onDestroy()
            return
        }
        PresenceHub.detach()
        demoSource.stop()
        // R1: flush the ride logger synchronously BEFORE super.onDestroy() cancels
        // lifecycleScope. A fire-and-forget launch would be cancelled mid-write
        // (Room transaction) because super.onDestroy() tears down the scope
        // immediately after this block. runBlocking on IO dispatches the suspend
        // call onto a pool thread; withTimeout(4 s) ensures we can never ANR
        // indefinitely — a timeout is logged and swallowed so teardown continues.
        // endRide() is idempotent (serialises on a Mutex) so calling it here is
        // safe even though the Disconnected handler may have called it already.
        if (::rideLogger.isInitialized) {
            runBlocking(Dispatchers.IO) {
                try {
                    withTimeout(4_000L) { rideLogger.endRide() }
                } catch (t: Throwable) {
                    AppLog.w(tag, "onDestroy: rideLogger.endRide() timed-out or failed: ${t.message}")
                }
            }
        }
        phoneState.stop()
        weatherCache.stop()
        bleClient.disconnect()
        // PERF: also cancel BleClient's internal scope so any in-flight
        // connect()/readDeviceInfo() coroutines are torn down instead of
        // leaking until process death (audit finding 2.1 / 10.1).
        bleClient.shutdown()
        // Make sure we never leave the phone stuck in PRIORITY-only DND if the
        // service is torn down without going through Disconnected first.
        if (::dnd.isInitialized) dnd.restore()
        AppGraph.bleClient = null
        AppGraph.frameWriter = null
        AppGraph.navMux = null
        // Reset the public connection-state flow so the Home screen's
        // start/stop button text reflects "service is gone" (Idle) instead of
        // sticking on the last observed state (e.g. Disconnected/Failed/Ready).
        AppGraph.publishConnectionState(ConnectionState.Idle)
        TelemetryRepository.reset()
        super.onDestroy()
    }
}
