package dev.mrwick.redline.ui.settings

import android.app.Activity
import android.app.Application
import android.content.IntentSender
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mrwick.redline.ble.CompanionPresence
import dev.mrwick.redline.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Associates the picked dash with CompanionDeviceManager after pairing, so the OS can report
 * presence. Skipped below API 31 (no presence there). A refused or failed association is not an
 * error: the plain reconnect policy keeps working.
 */
class CompanionAssociationFlow(private val app: Application, private val settings: Settings, private val scope: CoroutineScope) {
    private val _pending = MutableStateFlow<IntentSender?>(null)

    /** The system confirmation dialog to launch, or null. */
    val pending: StateFlow<IntentSender?> = _pending
    private var mac: String? = null

    fun start(mac: String) {
        if (!CompanionPresence.presenceSupported) return
        this.mac = mac
        if (CompanionPresence.hasAssociation(app, mac)) { finish(mac); return }
        CompanionPresence.requestAssociation(app, mac) { _pending.value = it }
    }

    fun consumed() { _pending.value = null }

    fun onResult(ok: Boolean) {
        val m = mac ?: return
        if (ok) finish(m)
    }

    private fun finish(mac: String) {
        scope.launch { settings.setCompanionAssociationId(CompanionPresence.associationId(app, mac)) }
        CompanionPresence.startObserving(app, mac)
    }
}

/** Launches the pending association dialog of [flow]. Place once in the pairing screen. */
@Composable
fun CompanionAssociationEffect(flow: CompanionAssociationFlow) {
    val sender by flow.pending.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        flow.onResult(it.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(sender) {
        sender?.let {
            flow.consumed()
            launcher.launch(IntentSenderRequest.Builder(it).build())
        }
    }
}
