package dev.mrwick.redline.ble

import android.annotation.SuppressLint
import android.companion.CompanionDeviceService
import androidx.annotation.RequiresApi

/**
 * Receives OS presence callbacks for the associated dash (API 31+). The system binds this
 * service when the dash appears or disappears, even if the app process is not running.
 * The decisions are in [PresenceStateMachine] via [PresenceHub].
 */
@RequiresApi(31)
@SuppressLint("NewApi")
@Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
class BikePresenceService : CompanionDeviceService() {
    override fun onDeviceAppeared(address: String) = PresenceHub.onAppeared(applicationContext)
    override fun onDeviceDisappeared(address: String) = PresenceHub.onDisappeared(applicationContext)
}
