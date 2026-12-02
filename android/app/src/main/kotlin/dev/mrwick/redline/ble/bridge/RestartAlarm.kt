package dev.mrwick.redline.ble.bridge

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/**
 * PERF/reliability: when the user swipes the app away from Recents the
 * system may kill our foreground service shortly after (vendor OEMs are
 * especially aggressive here). Schedule an exact alarm to re-launch
 * [serviceClass] in ~1s so the bike connection stays up even when the app
 * task is dismissed.
 *
 * ASSUMED: SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM are granted (declared
 * in the manifest). On Android 12+ USE_EXACT_ALARM is auto-granted for
 * sideloaded apps; if neither is available the alarm scheduler will
 * throw SecurityException — we swallow it so the swipe-away itself
 * doesn't crash the dying process.
 */
fun scheduleRestartAlarm(service: Service, serviceClass: Class<out Service>) {
    try {
        val restart = Intent(service, serviceClass).setPackage(service.packageName)
        val pi = PendingIntent.getForegroundService(
            service,
            0,
            restart,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val am = service.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setExactAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 1_000,
            pi,
        )
    } catch (t: Throwable) {
        Log.w(BRIDGE_TAG, "onTaskRemoved restart-alarm failed: ${t.message}")
    }
}
