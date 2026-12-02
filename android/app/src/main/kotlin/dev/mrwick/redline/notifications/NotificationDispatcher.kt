package dev.mrwick.redline.notifications

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import android.util.Log
import dev.mrwick.redline.app.AppGraph
import dev.mrwick.redline.ble.ConnectionState
import dev.mrwick.redline.ble.FrameWriter
import dev.mrwick.redline.data.Settings
// PARKED (2026-06-04): Google Maps navigation is shelved.
// import dev.mrwick.redline.nav.GoogleMapsParser
// import dev.mrwick.redline.nav.MapsNavSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Singleton router for every NotificationListener event. [AlertClassifier] turns each
 * notification into an event, [AlertTracker] applies the call and message rules, and
 * [send] enqueues the frames.
 *
 * Keeps a small allowlist cache so we don't have to round-trip through DataStore
 * on every notification.
 */
object NotificationDispatcher {

    private val tag = "NotifDispatcher"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val allowlist = MutableStateFlow<Set<String>>(Settings.DEFAULT_ALLOWLIST)
    private val classifier = AlertClassifier { allowlist.value }
    private val tracker = AlertTracker { System.currentTimeMillis() }
    private var tickJob: Job? = null

    // PERF: NotificationListenerService can reconnect (system restarts the
    // listener after notification-access toggles, app updates, etc.). Each
    // reconnect previously stacked another forever-running collector on this
    // singleton's scope. Gate with an AtomicBoolean so we wire it exactly once
    // per process (audit findings 2.2 + 6.1).
    private val attached = AtomicBoolean(false)

    fun attach(context: Context) {
        if (!attached.compareAndSet(false, true)) return
        // PERF: explicit applicationContext + AppGraph singleton — guarantees
        // we never accidentally retain a non-application Context if a caller
        // ever passes one in, and shares the single Settings handle.
        val appCtx = context.applicationContext
        val s = AppGraph.settings(appCtx)
        scope.launch {
            s.mirrorAllowlist.collect { set -> allowlist.value = set }
        }
        scope.launch {
            AppGraph.connectionState.collect { deliver(tracker.setConnected(it is ConnectionState.Ready)) }
        }
    }

    fun onPosted(context: Context, sbn: StatusBarNotification) {
        try {
            // PARKED: Google Maps nav shelved — Maps notifications are ignored.
            // GoogleMapsParser.PKG_GOOGLE_MAPS -> handleMaps(context, sbn)
            val event = classifier.classify(
                sbn.packageName, sbn.key, sbn.notification?.category, sbn.notification?.flags ?: 0, extrasOf(sbn),
            )
            deliver(tracker.onEvent(event))
        } catch (t: Throwable) {
            Log.w(tag, "onPosted threw for ${sbn.packageName}", t)
        }
    }

    fun onRemoved(sbn: StatusBarNotification) {
        // PARKED: Google Maps nav shelved — nothing to clear on notification removal.
        // if (sbn.packageName == GoogleMapsParser.PKG_GOOGLE_MAPS) {
        //     MapsNavSource.clear()
        // }
        try {
            deliver(tracker.onEvent(classifier.classifyRemoved(sbn.packageName, sbn.key, extrasOf(sbn))))
        } catch (t: Throwable) {
            Log.w(tag, "onRemoved threw for ${sbn.packageName}", t)
        }
    }

    // PARKED (2026-06-04): Google Maps navigation is shelved. Revive together
    // with the imports + onPosted/onRemoved branches above and the NavMux maps
    // slot in BikeBridgeService.
    // private fun handleMaps(context: Context, sbn: StatusBarNotification) {
    //     val parsed = GoogleMapsParser.parse(context, sbn) ?: return
    //     MapsNavSource.update(parsed)
    // }

    private fun extrasOf(sbn: StatusBarNotification): AlertExtras {
        val e = sbn.notification?.extras
        return AlertExtras(
            title = e?.getString(Notification.EXTRA_TITLE),
            text = e?.getString(Notification.EXTRA_TEXT),
            // The badge count is the string key "android.number"; getInt returns 0 when absent.
            number = e?.getInt("android.number", 0)?.takeIf { it > 0 },
        )
    }

    private fun deliver(outs: List<AlertTracker.Out>) {
        outs.forEach { send(it.frame, it.note) }
        reschedule()
    }

    /** The only place that enqueues a frame. */
    private fun send(frame: ByteArray, note: String) {
        scope.launch { AppGraph.frameWriter?.enqueue(FrameWriter.Entry(FrameWriter.Priority.URGENT, frame, note)) }
    }

    @Synchronized
    private fun reschedule() {
        tickJob?.cancel()
        val at = tracker.nextDeadline() ?: run { tickJob = null; return }
        tickJob = scope.launch {
            delay((at - System.currentTimeMillis()).coerceAtLeast(0))
            deliver(tracker.tick())
        }
    }
}
