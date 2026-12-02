package dev.mrwick.redline.ui.lock

import androidx.biometric.BiometricManager

/** Authenticators the lock accepts: weak biometric or the device PIN, pattern or password. */
const val LOCK_AUTHENTICATORS =
    BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

/** True only when [canAuthenticate] reports that the prompt can run. Any other result keeps the app locked. */
fun canPrompt(canAuthenticate: Int): Boolean = canAuthenticate == BiometricManager.BIOMETRIC_SUCCESS

/**
 * Decides when the app must lock again after it was in the background.
 *
 * A new instance starts without a background mark, so process start is handled by
 * [AppLockViewModel] (locked by default). Not thread-safe: call from the main thread.
 */
class LockPolicy(private val clock: () -> Long) {

    private var backgroundedAt: Long? = null

    /** Call from `onStop`. Skip it for configuration changes such as rotation. */
    fun onBackground() {
        backgroundedAt = clock()
    }

    /** Call from `onStart`. Returns true when the app must lock. */
    fun onForeground(): Boolean {
        val at = backgroundedAt ?: return false
        backgroundedAt = null
        return clock() - at >= RELOCK_AFTER_MS
    }

    companion object {
        /** hypothesis: 2 min is a design choice. */
        const val RELOCK_AFTER_MS = 2 * 60 * 1000L
    }
}
