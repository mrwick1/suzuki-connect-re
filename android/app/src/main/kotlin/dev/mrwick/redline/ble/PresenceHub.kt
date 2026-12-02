package dev.mrwick.redline.ble

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Process-wide owner of the [PresenceStateMachine]. It feeds the machine with OS presence
 * signals ([BikePresenceService]) and link state ([attach]), then runs the actions.
 * Rules live in the machine. This class only wires them to Android.
 */
object PresenceHub {
    private const val TAG = "PresenceHub"
    private val machine = PresenceStateMachine { android.os.SystemClock.elapsedRealtime() }

    @Volatile private var client: BleClient? = null
    private var tickJob: Job? = null

    /** OS says the dash is in range. Runs from a [BikePresenceService] callback. */
    fun onAppeared(ctx: Context) = run(ctx.applicationContext, synchronized(machine) { machine.onAppeared() })

    /** OS says the dash left range. */
    fun onDisappeared(ctx: Context) = run(ctx.applicationContext, synchronized(machine) { machine.onDisappeared() })

    /**
     * Called from [BikeBridgeService.onCreate]. Watches link state for the machine, keeps
     * presence observing in step with the paired MAC, and reports "unsupported" when the
     * platform or the association is missing.
     */
    fun attach(ctx: Context, scope: CoroutineScope, bleClient: BleClient, settings: Settings) {
        val appCtx = ctx.applicationContext
        client = bleClient
        scope.launch {
            var previous: String? = null
            settings.bikeMac.distinctUntilChanged().collect { mac ->
                if (previous != null && previous != mac) CompanionPresence.forget(appCtx, previous!!)
                previous = mac
                if (mac == null) return@collect
                if (CompanionPresence.presenceSupported && CompanionPresence.hasAssociation(appCtx, mac)) {
                    CompanionPresence.startObserving(appCtx, mac)
                } else {
                    AppLog.i(TAG, "presence unavailable (api=${Build.VERSION.SDK_INT}) → fallback policy")
                    run(appCtx, synchronized(machine) { machine.onUnsupported() })
                }
            }
        }
        scope.launch {
            bleClient.state.collect { s ->
                when (s) {
                    is ConnectionState.Ready -> {
                        tickJob?.cancel()
                        run(appCtx, synchronized(machine) { machine.onLinkReady() })
                    }
                    is ConnectionState.Disconnected, is ConnectionState.Failed -> {
                        run(appCtx, synchronized(machine) { machine.onLinkLost() })
                        tickJob?.cancel()
                        tickJob = scope.launch {
                            delay(PresenceStateMachine.PRESENCE_WINDOW_MS)
                            run(appCtx, synchronized(machine) { machine.onTick() })
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    /** Called from [BikeBridgeService.onDestroy]. */
    fun detach() {
        tickJob?.cancel()
        client = null
    }

    private fun run(ctx: Context, actions: List<PresenceAction>) {
        for (a in actions) {
            AppLog.i(TAG, "action $a")
            when (a) {
                PresenceAction.START_SERVICE -> startService(ctx)
                PresenceAction.CONNECT_NOW, PresenceAction.USE_FALLBACK_POLICY -> client?.connectNow()
                PresenceAction.IDLE -> client?.idle()
            }
        }
    }

    private fun startService(ctx: Context) {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        if (!permitted) {
            AppLog.w(TAG, "BLUETOOTH_CONNECT missing; not starting service")
            return
        }
        try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, BikeBridgeService::class.java))
        } catch (t: Throwable) {
            AppLog.w(TAG, "startForegroundService failed: ${t.message}")
        }
    }
}
