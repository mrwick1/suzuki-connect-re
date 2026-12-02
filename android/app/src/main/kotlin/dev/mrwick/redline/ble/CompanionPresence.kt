package dev.mrwick.redline.ble

import android.annotation.SuppressLint
import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import dev.mrwick.redline.util.AppLog
import java.util.concurrent.Executor

/**
 * Thin wrapper over [CompanionDeviceManager] for the paired dash. All calls are best effort:
 * a failure is logged and the plain reconnect policy keeps working.
 * Nothing here ran on a device.
 */
object CompanionPresence {
    private const val TAG = "CompanionPresence"

    /** Presence observing exists from API 31. */
    val presenceSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun cdm(ctx: Context): CompanionDeviceManager? =
        ctx.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager

    /** True if the system holds an association for [mac]. */
    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    fun hasAssociation(ctx: Context, mac: String): Boolean {
        val m = cdm(ctx) ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                m.myAssociations.any { it.deviceMacAddress?.toString().equals(mac, ignoreCase = true) }
            } else {
                m.associations.any { it.equals(mac, ignoreCase = true) }
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "hasAssociation failed: ${t.message}")
            false
        }
    }

    /** Association id for [mac]. Null below API 33, which has no id API, or when none exists. */
    @SuppressLint("NewApi")
    fun associationId(ctx: Context, mac: String): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return try {
            cdm(ctx)?.myAssociations
                ?.firstOrNull { it.deviceMacAddress?.toString().equals(mac, ignoreCase = true) }?.id
        } catch (t: Throwable) {
            AppLog.w(TAG, "associationId failed: ${t.message}")
            null
        }
    }

    /**
     * Ask the system to associate the dash with the given [mac]. [onConfirm] gets the system
     * confirmation dialog to launch. Returns false if the request could not start.
     */
    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    fun requestAssociation(ctx: Context, mac: String, onConfirm: (IntentSender) -> Unit): Boolean {
        val m = cdm(ctx) ?: return false
        val filter = BluetoothLeDeviceFilter.Builder()
            .setScanFilter(ScanFilter.Builder().setDeviceAddress(mac).build())
            .build()
        val request = AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(true).build()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                m.associate(request, Executor { it.run() }, object : CompanionDeviceManager.Callback() {
                    override fun onAssociationPending(intentSender: IntentSender) = onConfirm(intentSender)
                    override fun onAssociationCreated(associationInfo: AssociationInfo) {}
                    override fun onFailure(error: CharSequence?) { AppLog.w(TAG, "associate failed: $error") }
                })
            } else {
                m.associate(request, object : CompanionDeviceManager.Callback() {
                    override fun onDeviceFound(chooserLauncher: IntentSender) = onConfirm(chooserLauncher)
                    override fun onFailure(error: CharSequence?) { AppLog.w(TAG, "associate failed: $error") }
                }, null)
            }
            true
        } catch (t: Throwable) {
            AppLog.w(TAG, "requestAssociation threw: ${t.message}")
            false
        }
    }

    /** Start OS presence callbacks for [mac] (API 31+, needs an association). Safe to call again. */
    @SuppressLint("NewApi", "MissingPermission")
    @Suppress("DEPRECATION")
    fun startObserving(ctx: Context, mac: String) {
        if (!presenceSupported) return
        try {
            cdm(ctx)?.startObservingDevicePresence(mac)
        } catch (t: Throwable) {
            AppLog.w(TAG, "startObservingDevicePresence failed: ${t.message}")
        }
    }

    /** Stop presence callbacks and drop the association for [mac]. */
    @SuppressLint("NewApi", "MissingPermission")
    @Suppress("DEPRECATION")
    fun forget(ctx: Context, mac: String) {
        val m = cdm(ctx) ?: return
        try {
            if (presenceSupported) m.stopObservingDevicePresence(mac)
            m.disassociate(mac)
        } catch (t: Throwable) {
            AppLog.w(TAG, "forget failed: ${t.message}")
        }
    }
}
