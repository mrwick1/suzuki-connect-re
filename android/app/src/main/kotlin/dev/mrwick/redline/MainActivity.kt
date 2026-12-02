package dev.mrwick.redline

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.viewModels
import androidx.lifecycle.ViewModelProvider
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.appcompat.app.AppCompatActivity
import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.ui.theme.GixxerTheme
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.mrwick.redline.ui.compose.FrameComposerScreen
import dev.mrwick.redline.ui.compose.FrameComposerViewModel
import dev.mrwick.redline.ui.dashboard.DashboardScreen
import dev.mrwick.redline.ui.dashboard.DashboardViewModel
import dev.mrwick.redline.ui.home.HomeScreen
import dev.mrwick.redline.ui.diagnostics.DiagnosticsScreen
import dev.mrwick.redline.ui.inspector.InspectorScreen
import dev.mrwick.redline.ui.inspector.InspectorViewModel
import dev.mrwick.redline.ui.KeepScreenOnEffect
import dev.mrwick.redline.ui.lock.AppLockGate
import dev.mrwick.redline.ui.lock.AppLockViewModel
import dev.mrwick.redline.ui.lock.LockPolicy
import dev.mrwick.redline.ui.maintenance.ServiceHistoryScreen
import dev.mrwick.redline.ui.maintenance.ServiceHistoryViewModel
import dev.mrwick.redline.ui.mileage.MileageScreen
import dev.mrwick.redline.ui.mileage.MileageViewModel
import dev.mrwick.redline.ui.onboarding.OnboardingScreen
import dev.mrwick.redline.ui.onboarding.OnboardingViewModel
import androidx.compose.ui.Alignment
import androidx.compose.material3.CircularProgressIndicator
import kotlinx.coroutines.flow.first
import dev.mrwick.redline.ui.safety.SafetyViewModel
import dev.mrwick.redline.ui.settings.AllowlistScreen
import dev.mrwick.redline.ui.settings.AllowlistViewModel
import dev.mrwick.redline.ui.settings.PairingScreen
import dev.mrwick.redline.ui.settings.PairingViewModel
import dev.mrwick.redline.ui.settings.SettingsScreen
import dev.mrwick.redline.ui.settings.SettingsViewModel
import dev.mrwick.redline.ui.stats.StatsScreen
import dev.mrwick.redline.ui.stats.StatsViewModel
import dev.mrwick.redline.ui.trips.PostRideSummaryHost
import dev.mrwick.redline.ui.trips.TripDetailScreen
import dev.mrwick.redline.ui.trips.TripsScreen
import dev.mrwick.redline.ui.trips.TripsViewModel
import dev.mrwick.redline.ui.routes.RouteRepeatScreen
import dev.mrwick.redline.ui.wrapped.WrappedScreen
import dev.mrwick.redline.app.AppEvent
import dev.mrwick.redline.app.AppEvents
import dev.mrwick.redline.app.AppGraph
import dev.mrwick.redline.ui.active.ActiveRideLayer
import kotlinx.coroutines.launch

/**
 * Entry activity. FragmentActivity for biometric prompt compatibility (see ui/lock).
 * Hosts a 5-tab bottom-nav (Home / Dashboard / Stats / Trips / Settings) + sub-routes
 * for pairing, allowlist, trip detail, composer, inspector.
 */
class MainActivity : AppCompatActivity() {

    private val lockPolicy = LockPolicy { SystemClock.elapsedRealtime() }
    private val lockVm: AppLockViewModel by viewModels {
        ViewModelProvider.AndroidViewModelFactory(application)
    }

    override fun onStart() {
        super.onStart()
        if (lockPolicy.onForeground()) lockVm.reset()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) lockPolicy.onBackground()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // PERF / correctness: declare edge-to-edge BEFORE super.onCreate so the
        // system handles status + navigation bar layout instead of the app
        // fighting it on every frame. Without this, Android 15+ logs warnings
        // and applies a default backwards-compat overlay that triggers extra
        // window inset recomputations on background/foreground transitions.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // NB: we deliberately do NOT request permissions or start the BLE
        // foreground service here. On a fresh install BLUETOOTH_CONNECT isn't
        // granted yet, and starting a `connectedDevice` foreground service
        // without it throws SecurityException on Android 14+ → crash-on-launch.
        // First-run permission requests + the initial service start are owned by
        // the onboarding wizard (OnboardingScreen); returning users get a
        // permission-guarded auto-start in OnboardingGate below.
        setContent {
            GixxerTheme {
                OnboardingGate {
                    AppLockGate(lockVm) {
                        AppShell()
                        // Drives FLAG_KEEP_SCREEN_ON on this activity's window based on
                        // the user's pref + live connection state. Cleared on dispose.
                        KeepScreenOnEffect()
                    }
                }
            }
        }
    }

}

/**
 * Full-screen overlay that hides [content] until the first-run wizard is
 * complete. Mirrors the [AppLockGate] pattern.
 *
 * - While loading the flag (one DataStore read), shows a blank+spinner so we
 *   don't flash the app shell.
 * - When the flag is false, shows [OnboardingScreen]; completion flips the
 *   flag and this gate dismisses on the next recomposition.
 * - When true, just renders [content].
 */
@Composable
private fun OnboardingGate(content: @Composable () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // PERF: process-wide Settings singleton via AppGraph (audit finding 1.7).
    val settings = remember(ctx) { AppGraph.settings(ctx) }
    // null = still loading; we want to avoid showing the app shell briefly
    // before the gate kicks in for a never-onboarded user.
    val onboardingDone by produceState<Boolean?>(initialValue = null) {
        value = try {
            settings.onboardingComplete.first()
        } catch (_: Throwable) {
            // ASSUMED: if DataStore read fails for any reason, fall open so the
            // user isn't stuck on a spinner forever. Onboarding can be replayed
            // from settings later if we add a "reset onboarding" toggle.
            true
        }
        // After the initial read we don't need to keep observing — the wizard
        // setter triggers recomposition through the OnboardingViewModel path,
        // and the gate flips below via a second collector.
        settings.onboardingComplete.collect { value = it }
    }
    when (onboardingDone) {
        null -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        false -> {
            val vm: OnboardingViewModel = viewModel()
            OnboardingScreen(vm)
        }
        true -> {
            // Returning user (onboarding already done): auto-start the BLE bridge
            // so the bike connects without a manual button — but ONLY if the BLE
            // permission is present, so we never hit the connectedDevice-FGS
            // SecurityException that crashed first-run launches.
            val appCtx = ctx.applicationContext
            LaunchedEffect(Unit) {
                if (hasBleStartPermission(appCtx)) {
                    try {
                        androidx.core.content.ContextCompat.startForegroundService(
                            appCtx,
                            android.content.Intent(appCtx, dev.mrwick.redline.ble.BikeBridgeService::class.java),
                        )
                    } catch (t: Throwable) {
                        android.util.Log.w("MainActivity", "returning-user BLE auto-start failed", t)
                    }
                }
            }
            content()
        }
    }
}

/** True when the BLE foreground service can legally go `connectedDevice`:
 *  pre-Android-12 needs no runtime BLE permission; Android 12+ needs
 *  BLUETOOTH_CONNECT granted (the FGS-type "any of" requirement). */
private fun hasBleStartPermission(ctx: android.content.Context): Boolean =
    android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
        androidx.core.content.ContextCompat.checkSelfPermission(
            ctx, android.Manifest.permission.BLUETOOTH_CONNECT,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

private sealed class Tab(val route: String, val label: String, val icon: ImageVector) {
    data object Home : Tab("home", "Home", Icons.Default.Home)
    data object Dashboard : Tab("dashboard", "Dashboard", Icons.Default.Speed)
    data object Stats : Tab("stats", "Stats", Icons.Default.BarChart)
    data object Trips : Tab("trips", "Trips", Icons.Default.Route)
    data object Settings : Tab("settings", "Settings", Icons.Default.Settings)
}

private val tabs = listOf(Tab.Home, Tab.Dashboard, Tab.Stats, Tab.Trips, Tab.Settings)

/** Adapter from the internal `Tab` sealed class to the public GixxerNavTab DTO
 *  that the custom bottom-nav composable consumes. */
private val navTabs: List<dev.mrwick.redline.ui.nav.GixxerNavTab> = tabs.map { t ->
    dev.mrwick.redline.ui.nav.GixxerNavTab(route = t.route, label = t.label, icon = t.icon)
}

@Composable
private fun AppShell() {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: Tab.Home.route
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = context as? android.app.Activity

    // Post-ride summary: shows a Spotify-Wrapped-style dialog when a ride ends.
    // Consume-once pattern: the AppGraph signal is a process-level latch set by
    // the background BLE service on disconnect. If we rendered directly off it,
    // every Activity launch / recomposition-from-scratch would re-show the dialog
    // (it stays latched until an explicit UI dismiss). Instead we copy the
    // published id into local saveable UI state and clear the AppGraph signal
    // immediately, so it can't re-latch on background/reopen/recreation. The
    // dialog then stays up purely from `shownRideId` until the user dismisses it,
    // and `rememberSaveable` keeps it across config-change recreation (rotation).
    val pendingRideId by AppGraph.lastFinishedRideId.collectAsState()
    var shownRideId by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(pendingRideId) {
        pendingRideId?.let { id ->
            shownRideId = id
            AppGraph.clearLastFinishedRide() // consume immediately — can't re-latch
        }
    }
    shownRideId?.let { rideId ->
        PostRideSummaryHost(
            rideId = rideId,
            onDismiss = { shownRideId = null },
        )
    }

    // Active-ride metric: read from Settings so ActiveRideLayer knows which
    // metric to display in the overlay lower third.
    val activeRideMetric by AppGraph.settings(context).activeRideMetric.collectAsState(
        initial = dev.mrwick.redline.data.Settings.DEFAULT_ACTIVE_RIDE_METRIC,
    )

    // Process-wide one-shot event bus -> snackbar host. Lives at the shell so
    // any active screen (Dashboard, Settings, Trips, etc.) surfaces transient
    // signals fired from the foreground service (e.g. demo-mode auto-disable).
    // SnackbarHostState is remembered across recompositions so a snackbar that
    // started showing isn't lost when the user navigates between tabs.
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val settingsForEvents = remember(context) { AppGraph.settings(context) }
    LaunchedEffect(Unit) {
        AppEvents.events.collect { event ->
            when (event) {
                is AppEvent.DemoModeAutoDisabled -> {
                    // Drop any currently-shown snackbar so back-to-back
                    // auto-disables (e.g. user re-enabled, next a537 arrived)
                    // don't queue up behind a stale one.
                    snackbarHostState.currentSnackbarData?.dismiss()
                    val result = snackbarHostState.showSnackbar(
                        message = "Real bike telemetry detected — Demo mode turned off.",
                        actionLabel = "Undo",
                        withDismissAction = true,
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        // User explicitly chose to re-enable. The next a537 will
                        // disable it again — that's by design (see BikeBridgeService).
                        scope.launch { settingsForEvents.setDemoMode(true) }
                    }
                }
            }
        }
    }

    // Root-level back handler: when we're on the Home tab, "back" should minimise
    // the app (moveTaskToBack) rather than call finish(). This keeps BikeBridgeService
    // alive in the background and avoids the Suzuki Connect-style "exit?" UX.
    BackHandler(enabled = currentRoute == Tab.Home.route) {
        activity?.moveTaskToBack(true)
    }
    // From any non-Home top-level tab, "back" pops to Home instead of exiting.
    // Sub-routes (pairing/allowlist/trip/composer/about/inspector/mileage) fall
    // through to NavHost's default behaviour, which pops the back stack normally.
    BackHandler(enabled = currentRoute != Tab.Home.route && currentRoute in tabs.map { it.route }) {
        nav.navigate(Tab.Home.route) {
            popUpTo(Tab.Home.route) { inclusive = false }
            launchSingleTop = true
        }
    }

    // Active-ride overlay: wraps the Scaffold so the overlay is full-bleed,
    // covering bottom nav and status bar. The underlying UI stays composed
    // behind the overlay so returning is instant.
    ActiveRideLayer(metric = activeRideMetric) {
    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            // Custom premium nav (see ui/nav/GixxerBottomNav.kt) — replaces the M3
            // NavigationBar pill indicator with a minimal icon+label+accent-dot.
            // currentRoute may be a sub-route (e.g. "pairing"), in which case no
            // tab matches and all dots are hidden — that's the correct visual.
            dev.mrwick.redline.ui.nav.GixxerBottomNav(
                tabs = navTabs,
                currentRoute = currentRoute,
                onTabSelected = { tab ->
                    // Sub-route → tab tap: pop any sub-routes off and switch to
                    // the chosen tab. Without this branch the old code's
                    // popUpTo(Home) with saveState/restoreState could no-op when
                    // pairing screen was on top — user reported "tapping Home does
                    // nothing" from the pairing wizard.
                    val onSubRoute = currentRoute != null && currentRoute !in navTabs.map { it.route }
                    nav.navigate(tab.route) {
                        if (onSubRoute) {
                            // Hard pop — clear everything down to (and including)
                            // the start destination, then land on the chosen tab.
                            popUpTo(nav.graph.startDestinationId) { inclusive = false }
                        } else {
                            popUpTo(Tab.Home.route) { saveState = true }
                        }
                        launchSingleTop = true
                        restoreState = !onSubRoute
                    }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            NavHost(navController = nav, startDestination = Tab.Home.route) {
                composable(Tab.Home.route) {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    HomeScreen(
                        onOpenPairing = { nav.navigate("pairing") },
                        onStartRide = {
                            // No "manual ride start" API yet — rides auto-detect from
                            // telemetry. Sending the user to Trips is the most useful
                            // action this button can take today; future: bind to a
                            // manual rideLogger.startManual() once that exists.
                            nav.navigate(Tab.Trips.route) {
                                popUpTo(Tab.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenNav = {
                            // Launch Google Maps with no specific destination — opens
                            // the app to its main screen so the rider can search /
                            // navigate. Falls back to a generic geo: intent if Maps
                            // isn't installed (other map apps will handle it).
                            val launchMaps = ctx.packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
                            val intent = launchMaps ?: android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("geo:0,0?q="),
                            )
                            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            try { ctx.startActivity(intent) }
                            catch (_: android.content.ActivityNotFoundException) { /* no map app installed */ }
                        },
                        onOpenMaintenance = {
                            nav.navigate(Tab.Settings.route) {
                                popUpTo(Tab.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                    )
                }
                composable(Tab.Dashboard.route) {
                    DashboardScreen(
                        vm = viewModel(),
                        onOpenPairing = { nav.navigate("pairing") },
                    )
                }
                composable(Tab.Trips.route) {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val vm: TripsViewModel = viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            TripsViewModel(ctx.applicationContext) as T
                    })
                    TripsScreen(
                        vm,
                        onOpenRide = { rideId -> nav.navigate("trip/$rideId") },
                        onOpenSettings = { nav.navigate(Tab.Settings.route) },
                        onOpenRoutes = { nav.navigate("routes") },
                    )
                }
                composable("trip/{rideId}") { backStackEntry ->
                    val rideId = backStackEntry.arguments?.getString("rideId")?.toLongOrNull() ?: 0L
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val vm: TripsViewModel = viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            TripsViewModel(ctx.applicationContext) as T
                    })
                    TripDetailScreen(rideId, vm)
                }
                composable(Tab.Stats.route) {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val app = ctx.applicationContext as android.app.Application
                    val vm: StatsViewModel = viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            StatsViewModel(app) as T
                    })
                    StatsScreen(
                        vm,
                        onOpenSettings = { nav.navigate(Tab.Settings.route) },
                        onOpenMileage = { nav.navigate("mileage") },
                        onOpenWrapped = { nav.navigate("wrapped") },
                    )
                }
                composable("wrapped") {
                    WrappedScreen(onClose = { nav.popBackStack() })
                }
                composable("routes") {
                    RouteRepeatScreen(
                        onOpenRide = { rideId -> nav.navigate("trip/$rideId") },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable("mileage") {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val app = ctx.applicationContext as android.app.Application
                    val vm: MileageViewModel = viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            MileageViewModel(app) as T
                    })
                    MileageScreen(vm)
                }
                composable("service-history") {
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val app = ctx.applicationContext as android.app.Application
                    val vm: ServiceHistoryViewModel = viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            ServiceHistoryViewModel(app) as T
                    })
                    ServiceHistoryScreen(vm)
                }
                composable("inspector") {
                    val vm: InspectorViewModel = viewModel(factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                            InspectorViewModel(AppGraph.frameStream) as T
                    })
                    InspectorScreen(vm)
                }
                composable("diagnostics") { DiagnosticsScreen() }
                // PARKED (2026-06-04): maneuver/cluster-byte sweep is a navigation dev tool — shelved.
                composable("maneuver-sweep") { dev.mrwick.redline.ui.dev.ManeuverSweepScreen() }
                composable("weather-sweep") { dev.mrwick.redline.ui.dev.WeatherSweepScreen() }
                composable(Tab.Settings.route) {
                    SettingsScreen(
                        onOpenBike = { nav.navigate("settings/bike") },
                        onOpenCluster = { nav.navigate("settings/cluster") },
                        onOpenNotifications = { nav.navigate("settings/notifications") },
                        onOpenMaintenance = { nav.navigate("settings/maintenance") },
                        onOpenDeveloper = { nav.navigate("settings/developer") },
                        onOpenAbout = { nav.navigate("about") },
                    )
                }
                composable("settings/bike") {
                    dev.mrwick.redline.ui.settings.BikeSettingsScreen(
                        vm = viewModel(),
                        safetyVm = viewModel(),
                        onOpenPairing = { nav.navigate("pairing") },
                    )
                }
                composable("settings/cluster") {
                    dev.mrwick.redline.ui.settings.ClusterSettingsScreen(
                        vm = viewModel(),
                    )
                }
                composable("settings/notifications") {
                    dev.mrwick.redline.ui.settings.NotificationsSettingsScreen(
                        vm = viewModel(),
                        onOpenAllowlist = { nav.navigate("allowlist") },
                    )
                }
                composable("settings/maintenance") {
                    dev.mrwick.redline.ui.settings.MaintenanceSettingsScreen(
                        vm = viewModel(),
                        onOpenMileage = { nav.navigate("mileage") },
                        onOpenServiceHistory = { nav.navigate("service-history") },
                    )
                }
                composable("settings/developer") {
                    dev.mrwick.redline.ui.settings.DeveloperSettingsScreen(
                        vm = viewModel(),
                        onOpenInspector = { nav.navigate("inspector") },
                        onOpenDiagnostics = { nav.navigate("diagnostics") },
                        onOpenManeuverSweep = { nav.navigate("maneuver-sweep") },
                        onOpenWeatherSweep = { nav.navigate("weather-sweep") },
                    )
                }
                composable("pairing") {
                    PairingScreen(vm = viewModel(), onPaired = { nav.popBackStack() })
                }
                composable("allowlist") {
                    AllowlistScreen(vm = viewModel())
                }
                composable("composer") {
                    FrameComposerScreen(vm = viewModel())
                }
                composable("about") {
                    dev.mrwick.redline.ui.about.AboutScreen()
                }
            }
        }
    }
    } // end ActiveRideLayer
}
