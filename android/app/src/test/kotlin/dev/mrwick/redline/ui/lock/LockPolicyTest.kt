package dev.mrwick.redline.ui.lock

import androidx.biometric.BiometricManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockPolicyTest {
    private var now = 1_000L
    private val policy = LockPolicy { now }

    @Test fun coldStartWithoutBackgroundDoesNotRelock() {
        // Process start is locked by AppLockViewModel; the policy adds no extra lock.
        assertFalse(policy.onForeground())
    }

    @Test fun underLimitStaysUnlocked() {
        policy.onBackground()
        now += LockPolicy.RELOCK_AFTER_MS - 1
        assertFalse(policy.onForeground())
    }

    @Test fun atLimitLocks() {
        policy.onBackground()
        now += LockPolicy.RELOCK_AFTER_MS
        assertTrue(policy.onForeground())
    }

    @Test fun configChangeNotCountedWhenCallerSkipsBackground() {
        // MainActivity skips onBackground() when isChangingConfigurations is true.
        now += LockPolicy.RELOCK_AFTER_MS * 5
        assertFalse(policy.onForeground())
    }

    @Test fun markIsConsumedOnForeground() {
        policy.onBackground()
        now += LockPolicy.RELOCK_AFTER_MS
        assertTrue(policy.onForeground())
        now += LockPolicy.RELOCK_AFTER_MS
        assertFalse(policy.onForeground())
    }

    @Test fun onlySuccessAllowsPrompt() {
        assertTrue(canPrompt(BiometricManager.BIOMETRIC_SUCCESS))
        assertFalse(canPrompt(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED))
        assertFalse(canPrompt(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE))
        assertFalse(canPrompt(BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED))
        assertFalse(canPrompt(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE))
    }
}
