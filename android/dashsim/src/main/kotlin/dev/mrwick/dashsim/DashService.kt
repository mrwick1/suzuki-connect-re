package dev.mrwick.dashsim

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope

class DashService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (DashSimState.server != null) return START_NOT_STICKY
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        try {
            DashServer(applicationContext, lifecycleScope).also {
                DashSimState.server = it
                it.start()
            }
        } catch (e: RuntimeException) {
            DashSimState.ui.value = UiState(error = "start failed: ${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        DashSimState.server?.stop()
        DashSimState.server = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Dash sim", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Dash sim running")
            .setContentText("Advertising as ${DashServer.BLE_NAME}")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "dashsim"
        private const val ACTION_STOP = "dev.mrwick.dashsim.STOP"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, DashService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, DashService::class.java).setAction(ACTION_STOP))
        }
    }
}
