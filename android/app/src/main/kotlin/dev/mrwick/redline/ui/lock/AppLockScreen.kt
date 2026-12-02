package dev.mrwick.redline.ui.lock

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mrwick.redline.ui.theme.GixxerTokens

/**
 * Wraps content behind the app lock gate.
 *
 * Three states:
 *  - Not ready (DataStore hasn't loaded yet): render a full-bleed brand placeholder so content
 *    never flashes before the lock state is known. Typically < 50 ms on first launch.
 *  - Locked: show the unlock screen with biometric prompt.
 *  - Unlocked / lock disabled: cross-fade content in via a 200 ms fade.
 *
 * The 200 ms fade uses tween() instead of SpringSweep because AnimatedVisibility's
 * enter/exit specs require FiniteAnimationSpec<Float>, and spring() is infinite by nature
 * when used as an enter/exit spec — the compiler rejects it. Noted per spec allowance.
 */
@Composable
fun AppLockGate(vm: AppLockViewModel, content: @Composable () -> Unit) {
    val enabled by vm.lockEnabled.collectAsStateWithLifecycle()
    val unlocked by vm.unlocked.collectAsStateWithLifecycle()
    val isReady by vm.isReady.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var needsScreenLock by remember { mutableStateOf(false) }

    when {
        // DataStore hasn't emitted yet — show brand placeholder to avoid content flash.
        !isReady -> BrandPlaceholder()

        // Lock disabled or session unlocked — cross-fade content in.
        !enabled || unlocked -> {
            AnimatedVisibility(
                visible = true,
                enter = fadeIn(animationSpec = tween(200)),
                exit = fadeOut(animationSpec = tween(200)),
            ) {
                content()
            }
        }

        // Locked — show unlock screen.
        else -> {
            AppLockScreen(
                needsScreenLock = needsScreenLock,
                onUnlock = {
                    needsScreenLock = !promptBiometric(ctx, onSuccess = { vm.markUnlocked() })
                },
                onOpenSecuritySettings = {
                    ctx.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                },
            )
        }
    }
}

/**
 * Full-bleed brand placeholder shown during the DataStore loading window.
 *
 * Renders [GixxerTokens.bg] background with a centered [Icons.Filled.TwoWheeler] glyph at
 * 64 dp in [GixxerTokens.textMuted]. Prevents any app content from flashing before lock state
 * is determined on cold start.
 */
@Composable
private fun BrandPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GixxerTokens.bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.TwoWheeler,
            contentDescription = null,
            tint = GixxerTokens.textMuted,
            modifier = Modifier.size(64.dp),
        )
    }
}

@Composable
private fun AppLockScreen(
    needsScreenLock: Boolean,
    onUnlock: () -> Unit,
    onOpenSecuritySettings: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Fingerprint, contentDescription = null, modifier = Modifier.size(72.dp))
            Spacer(modifier = Modifier.height(12.dp))
            Text("REDLINE is locked", style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(24.dp))
            Button(onClick = onUnlock) { Text("Unlock") }
            if (needsScreenLock) {
                Spacer(modifier = Modifier.height(16.dp))
                Text("Set a screen lock to use app lock", style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Button(onClick = onOpenSecuritySettings) { Text("Open security settings") }
            }
        }
    }
}

/**
 * Shows the prompt. Returns false when it cannot run (no secure screen lock, or the context is
 * not a [FragmentActivity]); the app then stays locked. Weak biometric or device credential is
 * one combination the biometric 1.1.0 library supports on every API level (verified in
 * `AuthenticatorUtils.isSupportedCombination`), so API 29 needs no special path.
 * No negative button: the builder throws when one is set together with device credential.
 */
private fun promptBiometric(context: Context, onSuccess: () -> Unit): Boolean {
    val activity = context as? FragmentActivity ?: return false
    if (!canPrompt(BiometricManager.from(context).canAuthenticate(LOCK_AUTHENTICATORS))) return false
    val executor = ContextCompat.getMainExecutor(context)
    val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            onSuccess()
        }
    })
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle("Unlock REDLINE")
        .setSubtitle("Authenticate to continue")
        .setAllowedAuthenticators(LOCK_AUTHENTICATORS)
        .build()
    prompt.authenticate(info)
    return true
}
