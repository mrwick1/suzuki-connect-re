package dev.mrwick.redline.ble.bridge

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.mrwick.redline.GixxerApp
import dev.mrwick.redline.R
import dev.mrwick.redline.data.Settings
import dev.mrwick.redline.location.RideLocationTracker
import dev.mrwick.redline.safety.CrashDetector
import dev.mrwick.redline.safety.SosAlarmReceiver
import dev.mrwick.redline.safety.SosController
import dev.mrwick.redline.safety.SosScreen
import dev.mrwick.redline.telemetry.TelemetryRepository
import dev.mrwick.redline.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Safety: SOS controller is always available (used by Settings test button and by the
 * auto-fire path below). [CrashDetector] is opt-in — only run while
 * settings.crashDetectionEnabled is true.
 *
 * [context] is the hosting service; it is used for startActivity and system services.
 */
class CrashSosCoordinator(
    private val context: Context,
    private val settings: Settings,
    rideLocationTracker: RideLocationTracker,
) {
    private val tag = BRIDGE_TAG
    private val appContext = context.applicationContext
    private lateinit var scope: CoroutineScope
    private var crashDetectorJob: Job? = null
    private val sos = SosController(appContext)
    private val crashDetector = CrashDetector(
        context = appContext,
        // Prefer GPS ground speed (independent of BLE telemetry); fall back to
        // the bike's reported speed when no GPS fix is active.
        latestSpeedKmh = {
            rideLocationTracker.samples.value?.speedMps?.let { (it * 3.6f).toInt() }
                ?: TelemetryRepository.latest.value?.speedKmh
        },
        onCrashSuspected = ::onCrashSuspected,
    )

    fun start(scope: CoroutineScope) {
        this.scope = scope
        scope.launch {
            settings.crashDetectionEnabled.distinctUntilChanged().collect { on ->
                crashDetectorJob?.cancel()
                crashDetectorJob = if (on) {
                    scope.launch { crashDetector.run() }
                } else {
                    null
                }
            }
        }
    }

    /**
     * Called by [CrashDetector] when an impact + stillness pattern is observed.
     *
     * Robustness changes:
     *  - Arms a *persisted* SOS countdown ([Settings.sosArmed]) and schedules an
     *    AlarmManager exact alarm at the deadline, so the SOS fires even if this
     *    process is killed during the countdown (the old in-process `delay` died
     *    with the process — the worst case in a real crash).
     *  - Shows the cancel UI via a HIGH-importance full-screen-intent notification
     *    (promotes from the background, where a bare `startActivity` is dropped).
     *  - The rider's "I'm OK" disarms [Settings.sosArmed]; the alarm then no-ops.
     */
    private fun onCrashSuspected() {
        SosScreen.okPressed = false
        scope.launch { settings.setSosArmed(true) }

        // Schedule the firing alarm (survives process death).
        val firePending = PendingIntent.getBroadcast(
            appContext,
            SosAlarmReceiver.REQUEST_CODE,
            Intent(appContext, SosAlarmReceiver::class.java)
                .setAction(SosAlarmReceiver.ACTION_FIRE_SOS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val deadline = SystemClock.elapsedRealtime() + SosScreen.COUNTDOWN_SECONDS * 1_000L
        val am = context.getSystemService(AlarmManager::class.java)
        var alarmScheduled = false
        try {
            am?.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, firePending)
            alarmScheduled = am != null
        } catch (t: SecurityException) {
            AppLog.w(tag, "exact alarm denied — falling back to in-process timer: ${t.message}")
        }
        // Fallback in-process timer if exact alarms aren't permitted on this device.
        if (!alarmScheduled) {
            scope.launch {
                delay(SosScreen.COUNTDOWN_SECONDS * 1_000L)
                if (settings.sosArmed.first()) {
                    sos.fire(settings.emergencyContactPhone.first(), sos.freshLocation())
                    settings.setSosArmed(false)
                }
            }
        }

        // Full-screen-intent prompt on the HIGH crash channel.
        val screenIntent = Intent(appContext, SosScreen::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val screenPending = PendingIntent.getActivity(
            appContext,
            1,
            screenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(appContext, GixxerApp.CHANNEL_CRASH_ALERT)
            .setContentTitle("Crash detected — tap if you're OK")
            .setContentText("SOS will fire in ${SosScreen.COUNTDOWN_SECONDS} seconds otherwise.")
            .setSmallIcon(R.drawable.ic_notification)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(screenPending, true)
            .setAutoCancel(true)
            .setTimeoutAfter((SosScreen.COUNTDOWN_SECONDS + 2) * 1_000L)
            .build()
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(SosController.NOTIF_ID_CRASH_PROMPT, n)

        // Direct launch too (covers the foregrounded-app case immediately).
        try {
            context.startActivity(screenIntent)
        } catch (t: Throwable) {
            Log.w(tag, "direct SosScreen launch failed (full-screen intent covers it): ${t.message}")
        }
    }
}
