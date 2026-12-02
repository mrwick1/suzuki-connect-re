package dev.mrwick.redline.ble.bridge

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import dev.mrwick.redline.GixxerApp
import dev.mrwick.redline.MainActivity
import dev.mrwick.redline.R
import dev.mrwick.redline.ble.ConnectionState
import dev.mrwick.redline.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Foreground-notification title for a connection state. */
internal fun notificationTitle(state: ConnectionState): String = when (state) {
    ConnectionState.Idle,
    ConnectionState.Connecting,
    ConnectionState.Discovering,
    -> "Connecting to bike…"
    ConnectionState.Ready -> "Bike connected"
    is ConnectionState.Disconnected -> "Disconnected — auto-reconnecting"
    is ConnectionState.Failed -> "Connection failed"
}

/** Foreground-notification body for a connection state. */
internal fun notificationText(state: ConnectionState): String = when (state) {
    ConnectionState.Ready -> "Tap to view dashboard"
    is ConnectionState.Failed -> state.reason
    else -> ""
}

/**
 * The foreground-service notification, kept in sync with the connection lifecycle so a
 * glance at the shade tells the rider whether the bike link is live. Tapping opens
 * MainActivity.
 */
class ServiceNotifications(private val service: Service) {

    /**
     * Build the foreground-service notification reflecting the current [ConnectionState].
     *
     * Title/body change with state so a glance at the shade tells the rider whether we're
     * connecting, connected, or auto-reconnecting after a drop. Tapping opens MainActivity.
     */
    fun build(state: ConnectionState): Notification {
        val openIntent = Intent(service, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            service,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(service, GixxerApp.CHANNEL_BIKE_SERVICE)
            .setContentTitle(notificationTitle(state))
            .setContentText(notificationText(state))
            .setSmallIcon(R.drawable.ic_notification)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(pi)
            .build()
            .apply { flags = flags or Notification.FLAG_ONGOING_EVENT }
    }

    /** Returns true if the foreground state was established. Returns false
     *  WITHOUT throwing when the BLE permission is missing or the OS rejects the
     *  start — the caller must then stop the service (we never crash). */
    fun startForeground(): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                service, android.Manifest.permission.BLUETOOTH_CONNECT,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            AppLog.w(BRIDGE_TAG, "BLUETOOTH_CONNECT not granted; skipping connectedDevice foreground")
            return false
        }
        return try {
            ServiceCompat.startForeground(
                service,
                NOTIFICATION_ID,
                build(ConnectionState.Idle),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
            true
        } catch (t: Throwable) {
            AppLog.e(BRIDGE_TAG, "startForeground(connectedDevice) failed", t)
            false
        }
    }

    /** Re-post the notification on every connection-state change. */
    fun start(scope: CoroutineScope, state: StateFlow<ConnectionState>) {
        scope.launch {
            state.collect { s ->
                NotificationManagerCompat.from(service).notify(NOTIFICATION_ID, build(s))
            }
        }
    }

    companion object {
        const val NOTIFICATION_ID = 1
    }
}
