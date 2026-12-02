package dev.mrwick.redline.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.mrwick.redline.ble.link.GattSlot
import dev.mrwick.redline.ble.link.LinkEvent
import dev.mrwick.redline.ble.link.ReconnectAction
import dev.mrwick.redline.ble.link.ReconnectPolicy
import dev.mrwick.redline.ble.link.SilenceWatchdog
import dev.mrwick.redline.util.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * Single-bike BLE client. Wraps Android's BluetoothGatt with a coroutine-friendly API.
 *
 * Per Phase 1 + R3 research:
 *   - Every attempt calls connectGatt on a fresh GATT object; the old one is closed first.
 *     Which attempt (direct, autoConnect, scan) and when comes from [ReconnectPolicy].
 *   - [SilenceWatchdog] forces a reconnect when a Ready link goes quiet.
 *   - Subscribe to NOTIFY_CHAR_UUID; bike will not stream until we WRITE first (a536 identity).
 *   - Writes use WRITE_TYPE_DEFAULT (with response) for the 1 Hz heartbeat throughput we need (A3).
 *   - All Bluetooth* operations require BLUETOOTH_CONNECT runtime permission on API 31+.
 */
@SuppressLint("MissingPermission") // caller verifies permission before constructing
class BleClient(private val context: Context) {

    private val tag = "BleClient"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _notifications = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val notifications: SharedFlow<ByteArray> = _notifications.asSharedFlow()

    private val _bikeInfo = MutableStateFlow<BikeInfo?>(null)
    val bikeInfo: StateFlow<BikeInfo?> = _bikeInfo.asStateFlow()

    private val gattSlot = GattSlot<BluetoothGatt> { it.disconnect(); it.close() }
    private val clock = { SystemClock.elapsedRealtime() }
    private val policy = ReconnectPolicy(clock)
    private val watchdog = SilenceWatchdog(clock)
    private var attemptJob: Job? = null
    private var watchdogJob: Job? = null
    private val writeMutex = Mutex()
    private val readMutex = Mutex()
    private val pendingWrite = AtomicReference<CompletableDeferred<Boolean>?>(null)
    private val pendingRead = AtomicReference<CompletableDeferred<ByteArray?>?>(null)
    private val pendingDescriptor = AtomicReference<CompletableDeferred<Boolean>?>(null)
    private val pendingMtu = AtomicReference<CompletableDeferred<Int>?>(null)

    /** Last MAC passed to [connect]; every reconnect attempt targets it. */
    @Volatile private var lastMac: String? = null

    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    /**
     * Start connecting to the given MAC. Returns immediately; observe `state` for progress.
     * Safe to call repeatedly — a second call replaces the previous attempt and restarts the retry tiers.
     */
    fun connect(mac: String) {
        lastMac = mac
        AppLog.i(tag, "connect() mac=$mac")
        scheduleAttempt(synchronized(policy) { policy.begin() })
    }

    /**
     * Presence says the bike is in range: connect directly now and restart the retry tiers.
     * No-op without a MAC, or while Ready or Discovering.
     */
    fun connectNow() {
        if (lastMac == null) return
        if (_state.value is ConnectionState.Ready || _state.value is ConnectionState.Discovering) return
        AppLog.i(tag, "connectNow()")
        scheduleAttempt(synchronized(policy) { policy.begin() })
    }

    /**
     * Presence says the bike left: drop pending retries and scans and wait in deep sleep
     * (autoConnect only). No-op without a MAC or while Ready.
     */
    fun idle() {
        if (lastMac == null || _state.value is ConnectionState.Ready) return
        AppLog.i(tag, "idle(): deep sleep")
        scheduleAttempt(synchronized(policy) { policy.enterDeepSleep() })
    }

    /** Tear down the connection and stop retrying. Idempotent. */
    fun disconnect() {
        AppLog.i(tag, "disconnect()")
        scope.launch { disconnectInternal() }
    }

    /**
     * Drop the current link and let [ReconnectPolicy] pick the next attempt.
     * Used when a Ready link is dead but the stack did not say so (silent bike, stuck writes).
     * No-op unless Ready.
     */
    fun reconnect(reason: String) {
        if (_state.value !is ConnectionState.Ready) return
        AppLog.w(tag, "reconnect: $reason")
        linkLost(gattSlot.value, LOCAL_FAILURE, LinkEvent.ConnectFailed(null))
    }

    /** Release resources permanently. After close(), this client can't be reused. */
    suspend fun close() {
        disconnectInternal()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
    }

    /**
     * PERF: synchronous teardown hook for use from
     * [android.app.Service.onDestroy], where suspending is not allowed.
     *
     * Cancels the internal [scope]'s job so any in-flight `connect()` /
     * `readDeviceInfo()` coroutines are torn down promptly instead of leaking
     * until the process is killed. The GATT layer is already closed by the
     * caller via [disconnect]. Idempotent.
     *
     * Prior to this hook, the scope only got cancelled by [close], which is a
     * `suspend` API and was never invoked anywhere in the app.
     */
    fun shutdown() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    private fun disconnectInternal() {
        synchronized(this) { attemptJob?.cancel(); watchdogJob?.cancel() }
        watchdog.onNotReady()
        if (!gattSlot.drop() && _state.value is ConnectionState.Idle) return
        _state.value = ConnectionState.Idle
    }

    /** Replace any pending attempt with [action]: wait its delay, connect fresh, then fail it on timeout. */
    @Synchronized
    private fun scheduleAttempt(action: ReconnectAction) {
        attemptJob?.cancel()
        attemptJob = scope.launch {
            if (action.delayMs > 0) delay(action.delayMs)
            val mac = lastMac ?: return@launch
            runAttempt(action, mac)
        }
    }

    private suspend fun runAttempt(action: ReconnectAction, mac: String) {
        val device: BluetoothDevice? = try {
            adapter?.getRemoteDevice(mac)
        } catch (e: IllegalArgumentException) {
            AppLog.e(tag, "invalid MAC: $mac", e)
            gattSlot.drop()
            _state.value = ConnectionState.Failed("invalid MAC: $mac")
            return
        }
        if (device == null) {
            AppLog.e(tag, "Bluetooth adapter unavailable")
            gattSlot.drop()
            _state.value = ConnectionState.Failed("Bluetooth adapter unavailable")
            return
        }
        _state.value = ConnectionState.Connecting
        var timeoutMs = action.attemptTimeoutMs
        if (action.mode == ReconnectAction.Mode.SCAN) {
            gattSlot.drop()
            if (!scanFor(mac, action.attemptTimeoutMs ?: ReconnectPolicy.SCAN_TIMEOUT_MS)) {
                AppLog.w(tag, "scan: bike not seen")
                linkLost(null, LOCAL_FAILURE, LinkEvent.ConnectFailed(null))
                return
            }
            timeoutMs = ReconnectPolicy.DIRECT_ATTEMPT_TIMEOUT_MS
        }
        val autoConnect = action.autoConnect
        AppLog.i(tag, "connectGatt mode=${action.mode} autoConnect=$autoConnect transport=LE bondState=${device.bondState}")
        // Close the old GATT, then connect on a new object. A reused GATT never recovers from some stack errors.
        gattSlot.connectFresh {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(context, autoConnect, callback)
            }
        }
        if (timeoutMs == null) return
        delay(timeoutMs)
        if (_state.value is ConnectionState.Connecting) {
            AppLog.w(tag, "attempt ${action.mode} timed out after ${timeoutMs}ms")
            linkLost(gattSlot.value, LOCAL_FAILURE, LinkEvent.ConnectFailed(null))
        }
    }

    /** One scan filtered by [mac]. True if the bike was seen within [timeoutMs]. */
    private suspend fun scanFor(mac: String, timeoutMs: Long): Boolean {
        val scanner = adapter?.bluetoothLeScanner ?: return false
        val seen = CompletableDeferred<Boolean>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) { seen.complete(true) }
            override fun onScanFailed(errorCode: Int) {
                AppLog.w(tag, "scan failed errorCode=$errorCode")
                seen.complete(false)
            }
        }
        val filter = ScanFilter.Builder().setDeviceAddress(mac).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        return try {
            scanner.startScan(listOf(filter), settings, cb)
            withTimeoutOrNull(timeoutMs) { seen.await() } ?: false
        } catch (t: Throwable) {
            AppLog.w(tag, "scan threw: ${t.message}")
            false
        } finally {
            try { scanner.stopScan(cb) } catch (_: Throwable) { }
        }
    }

    /**
     * The link is gone or an attempt failed. Close [gatt] (if it is still the live one), publish
     * Disconnected and ask the policy for the next attempt. A stale [gatt] (already replaced) is ignored.
     */
    private fun linkLost(gatt: BluetoothGatt?, status: Int, event: LinkEvent) {
        if (gatt != null && gatt !== gattSlot.value) return
        synchronized(this) { watchdogJob?.cancel() }
        watchdog.onNotReady()
        gattSlot.drop()
        _state.value = ConnectionState.Disconnected(status)
        val next = synchronized(policy) { policy.onEvent(event) } ?: return
        AppLog.w(tag, "retry: ${next.mode} in ${next.delayMs}ms (status=$status)")
        scheduleAttempt(next)
    }

    /**
     * A handshake step failed. The link layer is up but the GATT handshake didn't complete.
     * Close the GATT and let [ReconnectPolicy] schedule a fresh attempt. Retries do not stop:
     * after an hour without Ready the policy falls to deep sleep (autoConnect only).
     */
    private fun failHandshake(gatt: BluetoothGatt, reason: String) {
        AppLog.w(tag, "handshake failed ($reason)")
        linkLost(gatt, LOCAL_FAILURE, LinkEvent.ConnectFailed(null))
    }

    /** Ready: reset the retry tiers and watch for a silent link. */
    private fun markReady() {
        synchronized(policy) { policy.onEvent(LinkEvent.Ready) }
        _state.value = ConnectionState.Ready
        watchdog.onReady()
        synchronized(this) {
            watchdogJob?.cancel()
            watchdogJob = scope.launch {
                while (isActive) {
                    val remaining = watchdog.remainingMs() ?: break
                    if (remaining == 0L) {
                        reconnect("no a537 for ${SilenceWatchdog.SILENCE_TIMEOUT_MS}ms")
                        break
                    }
                    delay(remaining)
                }
            }
        }
    }

    /**
     * Write a 30-byte frame to 0xFFF1.
     * Returns true on success (or false on timeout/failure).
     * Suspends until onCharacteristicWrite or 2s timeout. Serializes writes via mutex.
     */
    suspend fun write(frame: ByteArray): Boolean {
        if (frame.size != 30) {
            AppLog.w(tag, "write: expected 30 bytes, got ${frame.size}")
            return false
        }
        return writeMutex.withLock {
            val gatt = gattSlot.value ?: run {
                AppLog.w(tag, "write: no gatt (state=${_state.value})")
                return@withLock false
            }
            val characteristic = gatt.getService(SuzukiGatt.SERVICE_UUID)
                ?.getCharacteristic(SuzukiGatt.WRITE_CHAR_UUID) ?: run {
                AppLog.w(tag, "write: 0xFFF1 characteristic missing")
                return@withLock false
            }

            val deferred = CompletableDeferred<Boolean>()
            val typeHex = "0x${"%02x".format(frame[1].toInt() and 0xFF)}"

            // Retry on transient BUSY. Right after the post-discovery handshake the GATT
            // stack reports WRITE_REQUEST_BUSY (201) on the first few writeCharacteristic
            // calls for ~1 s — observed in the diag log even after the CCC descriptor
            // ack returned. Heartbeats eventually succeed, but URGENT identity (a536)
            // never reaches the bike, which then drops the link. The official Suzuki
            // app gets ~50 ms between CCC ack and identity write (M0 pcap), so the
            // window is real but narrow on most stacks. We poll up to ~2 s.
            var lastCode: Int = Int.MIN_VALUE
            var lastBool: Boolean = false
            val deadline = System.currentTimeMillis() + 2_000
            var attempt = 0
            while (true) {
                attempt++
                pendingWrite.set(deferred)
                val startedOk: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val code = gatt.writeCharacteristic(
                        characteristic, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                    )
                    lastCode = code
                    code == android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = frame
                    @Suppress("DEPRECATION")
                    characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    @Suppress("DEPRECATION")
                    val r = gatt.writeCharacteristic(characteristic)
                    lastBool = r
                    r
                }
                if (startedOk) break
                pendingWrite.set(null)
                if (System.currentTimeMillis() >= deadline) {
                    AppLog.w(
                        tag,
                        "write: rejected after $attempt attempts type=$typeHex " +
                            "lastCode=$lastCode lastBool=$lastBool (${writeStatusName(lastCode)})",
                    )
                    return@withLock false
                }
                // Short backoff before retry. The stack typically clears within 50-150 ms
                // after a fresh descriptor write.
                delay(50)
            }
            if (attempt > 1) {
                AppLog.i(tag, "write: ok type=$typeHex after $attempt attempts (busy backoff)")
            }
            val result = withTimeoutOrNull(2_000) { deferred.await() } ?: run {
                AppLog.w(tag, "write: ack timeout 2s (type=0x${"%02x".format(frame[1].toInt() and 0xFF)})")
                pendingWrite.set(null)
                false
            }
            if (result) AppLog.d(tag, "write ok type=0x${"%02x".format(frame[1].toInt() and 0xFF)}")
            result
        }
    }

    /**
     * Reproduces the post-discovery handshake that the official Suzuki Connect app
     * performs (per DISCOVERIES.md 2026-05-24 trace + the M0 pcap capture):
     *   1. requestMtu(65) — bike caps at 65 anyway; bumping past the default 23 avoids
     *      any chance of write fragmentation on 30-byte frames.
     *   2. ~500 ms quiet gap. The Suzuki app does this via a `postDelayed(500)` in
     *      `MyBleService.a(BleDevice)`; if we skip it, the next op races the GATT
     *      stack's internal queue and the descriptor write often fails fast.
     *   3. setCharacteristicNotification + write CCC=ENABLE_NOTIFICATION.
     *   4. **Wait for onDescriptorWrite** before flipping to Ready. This was the bug:
     *      we were marking Ready immediately, BikeBridgeService enqueued the identity
     *      (a536) frame, and writeCharacteristic returned false because the descriptor
     *      write was still in flight — Android allows only one outstanding GATT op.
     *      The bike never saw a536, sat in pairing mode, and dropped the link after
     *      ~30 s (observed CONN_TIMEOUT status=8 in the diag log).
     *   5. Mark Ready → BikeBridgeService's state collector enqueues identity, which
     *      now drains cleanly because the GATT queue is empty.
     *   6. Kick off the optional Device Info (0x180A) reads in the background.
     */
    private suspend fun runHandshake(gatt: BluetoothGatt) {
        // (1) MTU. Request 65 to match the Server Rx MTU seen in the M0 pcap.
        // ASSUMED (single capture): the bike caps at 65 — treat as a per-bike
        // observation, not a universal fact. Bumping past the default 23 avoids
        // write fragmentation on 30-byte frames.
        val mtuDeferred = CompletableDeferred<Int>()
        pendingMtu.set(mtuDeferred)
        val mtuReq = try { gatt.requestMtu(65) } catch (t: Throwable) {
            AppLog.w(tag, "requestMtu threw", t); false
        }
        if (!mtuReq) {
            AppLog.w(tag, "requestMtu(65) returned false; proceeding anyway")
            pendingMtu.set(null)
        } else {
            val mtu = withTimeoutOrNull(2_000) { mtuDeferred.await() } ?: -1
            when {
                mtu <= 0 -> AppLog.w(tag, "MTU negotiation failed/timeout; proceeding with default")
                // 30-byte frame + 3-byte ATT header = 33. Below this, writes would
                // fragment, which the bike's single-PDU frame format doesn't expect.
                mtu < 33 -> AppLog.w(tag, "negotiated MTU=$mtu < 33 — 30-byte frames may fragment")
            }
        }

        // (2) Quiet gap. Matches Suzuki app's postDelayed(500) before subscribing.
        delay(500)

        // (3) Subscribe to 0xFFF2 notify + write CCC = ENABLE_NOTIFICATION.
        val notifyChar = gatt.getService(SuzukiGatt.SERVICE_UUID)
            ?.getCharacteristic(SuzukiGatt.NOTIFY_CHAR_UUID)
        if (notifyChar == null) {
            AppLog.e(tag, "notify characteristic 0xFFF2 missing")
            failHandshake(gatt, "notify characteristic 0xFFF2 missing")
            return
        }
        val enabled = gatt.setCharacteristicNotification(notifyChar, true)
        AppLog.i(tag, "setCharacteristicNotification(0xFFF2)=$enabled")
        if (!enabled) {
            failHandshake(gatt, "setCharacteristicNotification failed")
            return
        }
        val ccc = notifyChar.getDescriptor(SuzukiGatt.CCC_DESCRIPTOR_UUID)
        if (ccc == null) {
            AppLog.e(tag, "CCC descriptor missing on 0xFFF2; cannot enable notify")
            failHandshake(gatt, "CCC descriptor missing")
            return
        }

        // (4) Write CCC = ENABLE_NOTIFICATION and wait for the ack — the gate
        // before Ready. Retry a few times: the ack occasionally times out on a
        // congested stack right after discovery, and a single miss used to wedge
        // the connection permanently (now a bounded reconnect catches the rest).
        var cccOk = false
        for (cccAttempt in 1..3) {
            val descDeferred = CompletableDeferred<Boolean>()
            pendingDescriptor.set(descDeferred)
            val cccStarted = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(ccc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                        android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    ccc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(ccc)
                }
            } catch (t: Throwable) {
                AppLog.e(tag, "writeDescriptor(CCC) threw", t); false
            }
            if (!cccStarted) {
                pendingDescriptor.set(null)
                AppLog.w(tag, "writeDescriptor(CCC) rejected (attempt $cccAttempt/3)")
                delay(250)
                continue
            }
            cccOk = withTimeoutOrNull(2_000) { descDeferred.await() } ?: false
            if (cccOk) break
            pendingDescriptor.set(null)
            AppLog.w(tag, "CCC descriptor write ack timeout (attempt $cccAttempt/3)")
            delay(300)
        }
        if (!cccOk) {
            failHandshake(gatt, "CCC descriptor write did not ack")
            return
        }
        AppLog.i(tag, "CCC notify-enable ack received — handshake clear to send")

        // (5) Mark Ready. BikeBridgeService's state collector reacts immediately by
        // enqueueing the a536 identity frame to URGENT, which the drain writes next.
        if (gattSlot.value !== gatt) return // link dropped during the handshake; linkLost already ran
        markReady()
        AppLog.i(tag, "Ready — bike connected and notify subscription armed")

        // (6) Background device-info read.
        scope.launch { readDeviceInfo(gatt) }
    }

    /**
     * Read all standard Device Information Service (0x180A) characteristics serially
     * and publish a [BikeInfo] snapshot. Per BluetoothGatt contract, only one read
     * can be outstanding at a time, so this iterates with [readMutex] held.
     * Missing characteristics are skipped silently.
     */
    private suspend fun readDeviceInfo(gatt: BluetoothGatt) {
        val service = gatt.getService(SuzukiGatt.DEVICE_INFO_SERVICE) ?: return
        // ASSUMED: ASCII decode for the string characteristics matches what the bike
        // actually publishes (Phase 1 NOTES.md shows printable ASCII for these).
        suspend fun readString(uuid: java.util.UUID): String? {
            val c = service.getCharacteristic(uuid) ?: return null
            val raw = readCharacteristic(gatt, c) ?: return null
            return runCatching { String(raw, Charsets.US_ASCII).trim(' ', ' ', '\t', '\n', '\r') }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
        }
        suspend fun readHex(uuid: java.util.UUID): String? {
            val c = service.getCharacteristic(uuid) ?: return null
            val raw = readCharacteristic(gatt, c) ?: return null
            return raw.joinToString(" ") { "%02x".format(it.toInt() and 0xff) }
        }

        val info = BikeInfo(
            manufacturer = readString(SuzukiGatt.CHAR_MANUFACTURER),
            modelNumber = readString(SuzukiGatt.CHAR_MODEL_NUMBER),
            serialNumber = readString(SuzukiGatt.CHAR_SERIAL_NUMBER),
            firmwareRevision = readString(SuzukiGatt.CHAR_FIRMWARE_REV),
            softwareRevision = readString(SuzukiGatt.CHAR_SOFTWARE_REV),
            hardwareRevision = readString(SuzukiGatt.CHAR_HARDWARE_REV),
            systemId = readHex(SuzukiGatt.CHAR_SYSTEM_ID),
            pnpId = readHex(SuzukiGatt.CHAR_PNP_ID),
            ieeeCert = readHex(SuzukiGatt.CHAR_IEEE_CERT),
        )
        _bikeInfo.value = info
    }

    /**
     * Issue a single characteristic read and suspend until [onCharacteristicRead]
     * delivers the value, or 2s elapses. Returns null on failure / timeout / GATT error.
     * Serialised via [readMutex] so callers can chain reads back-to-back.
     */
    private suspend fun readCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ): ByteArray? = readMutex.withLock {
        val deferred = CompletableDeferred<ByteArray?>()
        pendingRead.set(deferred)
        val started = try {
            gatt.readCharacteristic(characteristic)
        } catch (t: Throwable) {
            Log.w(tag, "readCharacteristic threw for ${characteristic.uuid}", t)
            false
        }
        if (!started) {
            pendingRead.set(null)
            return@withLock null
        }
        withTimeoutOrNull(2_000) { deferred.await() } ?: run {
            pendingRead.set(null)
            null
        }
    }

    private val callback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val nState = when (newState) {
                BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
                BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
                BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
                BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"
                else -> "state=$newState"
            }
            AppLog.i(tag, "onConnectionStateChange status=$status (${gattStatusName(status)}) newState=$nState")
            if (gatt !== gattSlot.value) {
                AppLog.d(tag, "ignoring callback from a replaced gatt")
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    synchronized(policy) { policy.onEvent(LinkEvent.Connected) }
                    synchronized(this@BleClient) { attemptJob?.cancel() } // connected: the attempt timeout no longer applies
                    _state.value = ConnectionState.Discovering
                    val ok = gatt.discoverServices()
                    AppLog.i(tag, "discoverServices started=$ok")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    AppLog.w(tag, "disconnected; status=$status (${gattStatusName(status)})")
                    linkLost(gatt, status, LinkEvent.Disconnected(status))
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                AppLog.e(tag, "service discovery failed status=$status (${gattStatusName(status)})")
                failHandshake(gatt, "service discovery failed status=$status")
                return
            }
            val services = gatt.services.joinToString(", ") { it.uuid.toString().substring(0, 8) }
            AppLog.i(tag, "services discovered (${gatt.services.size}): $services")
            // Drive the rest of the handshake on our scope so we can `delay` and `await`
            // the descriptor/MTU callbacks. The Suzuki Connect APK does exactly this
            // sequence (see DISCOVERIES.md 2026-05-24 "Connection handshake fully
            // mapped") and the captured pcap (captures/m0-pairing-and-first-nav…)
            // confirms the order: MTU exchange → ~500ms gap → CCC write → wait for
            // ack → identity (a536) write → bike streams a537.
            scope.launch { runHandshake(gatt) }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            AppLog.i(tag, "onMtuChanged mtu=$mtu status=$status (${gattStatusName(status)})")
            pendingMtu.getAndSet(null)?.complete(if (status == BluetoothGatt.GATT_SUCCESS) mtu else -1)
        }

        @Deprecated("Pre-Tiramisu API")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            AppLog.d(tag, "onDescriptorWrite uuid=${descriptor.uuid} status=$status (${gattStatusName(status)})")
            pendingDescriptor.getAndSet(null)?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            pendingWrite.getAndSet(null)?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        @Deprecated("Pre-Tiramisu API")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            val bytes = characteristic.value
            val ok = status == BluetoothGatt.GATT_SUCCESS && bytes != null
            pendingRead.getAndSet(null)?.complete(if (ok) bytes!!.copyOf() else null)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            val ok = status == BluetoothGatt.GATT_SUCCESS
            pendingRead.getAndSet(null)?.complete(if (ok) value.copyOf() else null)
        }

        @Deprecated("Pre-Tiramisu API")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == SuzukiGatt.NOTIFY_CHAR_UUID) {
                @Suppress("DEPRECATION")
                characteristic.value?.let { deliver(it.copyOf()) }
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == SuzukiGatt.NOTIFY_CHAR_UUID) {
                deliver(value.copyOf())
            }
        }
    }

    /** Type `'7'` frames (0xA5 0x37) feed the silence watchdog. Every notify goes to subscribers. */
    private fun deliver(bytes: ByteArray) {
        if (bytes.size > 1 && bytes[0] == 0xA5.toByte() && bytes[1] == 0x37.toByte()) watchdog.onFrame7()
        _notifications.tryEmit(bytes)
    }

    /** Friendly name for a [BluetoothStatusCodes] return from `writeCharacteristic`
     *  (TIRAMISU+ overload). Helps the diag log say "BUSY" not "201". */
    private fun writeStatusName(code: Int): String = when (code) {
        android.bluetooth.BluetoothStatusCodes.SUCCESS -> "SUCCESS"
        100 -> "ERROR_BLUETOOTH_NOT_ALLOWED"
        101 -> "ERROR_BLUETOOTH_NOT_ENABLED"
        102 -> "ERROR_DEVICE_NOT_BONDED"
        103 -> "ERROR_GATT_WRITE_NOT_ALLOWED"
        201 -> "ERROR_GATT_WRITE_REQUEST_BUSY"
        Int.MIN_VALUE -> "(unset — pre-Tiramisu path)"
        else -> "code=$code"
    }

    /** Friendly name for a BluetoothGatt status int. Pulled from `gatt_api.h` /
     *  `BluetoothGatt` constants. Anything not listed is returned as-is. */
    private fun gattStatusName(status: Int): String = when (status) {
        BluetoothGatt.GATT_SUCCESS -> "SUCCESS"
        BluetoothGatt.GATT_READ_NOT_PERMITTED -> "READ_NOT_PERMITTED"
        BluetoothGatt.GATT_WRITE_NOT_PERMITTED -> "WRITE_NOT_PERMITTED"
        BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION -> "INSUFF_AUTH"
        BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED -> "REQ_NOT_SUPPORTED"
        BluetoothGatt.GATT_INVALID_OFFSET -> "INVALID_OFFSET"
        BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH -> "INVALID_ATTR_LEN"
        BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION -> "INSUFF_ENCRYPTION"
        BluetoothGatt.GATT_CONNECTION_CONGESTED -> "CONGESTED"
        BluetoothGatt.GATT_FAILURE -> "FAILURE"
        8 -> "CONN_TIMEOUT"          // 0x08 — bike out of range / powered off
        19 -> "REMOTE_USER_TERMINATED"// 0x13 — peer hung up
        22 -> "LOCAL_HOST_TERMINATED"// 0x16 — we hung up
        62 -> "FAILED_TO_ESTABLISH"  // 0x3E — typical with autoConnect when device gone
        133 -> "GATT_ERROR"          // 0x85 — generic; often "already bonded to another phone"
        147 -> "ATT_INVALID_HANDLE"
        else -> "$status"
    }
}

private const val LOCAL_FAILURE = -1 // not a stack status: handshake failure, attempt timeout, silence, stuck writes
