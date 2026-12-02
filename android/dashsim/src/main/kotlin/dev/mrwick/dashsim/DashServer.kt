package dev.mrwick.dashsim

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import dev.mrwick.redline.protocol.decodeFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * BLE GATT server that plays the dash: service 0xFFF0, write 0xFFF1, notify 0xFFF2.
 * Permissions (BLUETOOTH_CONNECT / BLUETOOTH_ADVERTISE) must be granted before [start].
 */
@SuppressLint("MissingPermission")
class DashServer(private val context: Context, private val scope: CoroutineScope) {

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter = manager.adapter
    private val script = RideScript()
    private val lock = Any()
    private val connected = LinkedHashMap<String, BluetoothDevice>()
    private val subscribers = HashSet<String>()
    private var gatt: BluetoothGattServer? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var tickJob: Job? = null
    private var keyOffJob: Job? = null

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) = update { copy(advertising = true, error = null) }
        override fun onStartFailure(errorCode: Int) = update { copy(advertising = false, error = "advertise failed: $errorCode") }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            synchronized(lock) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    if (ui().keyedOff) { gatt?.cancelConnection(device); return }
                    connected[device.address] = device
                } else {
                    connected.remove(device.address)
                    subscribers.remove(device.address)
                }
                publishClients()
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            val ok = characteristic.uuid == WRITE_UUID
            if (ok) record(value)
            if (responseNeeded) {
                gatt?.sendResponse(
                    device, requestId,
                    if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_WRITE_NOT_PERMITTED,
                    offset, null,
                )
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            val ok = descriptor.uuid == CCCD_UUID && descriptor.characteristic.uuid == NOTIFY_UUID
            if (ok) synchronized(lock) {
                if (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) subscribers.add(device.address)
                else subscribers.remove(device.address)
                publishClients()
            }
            if (responseNeeded) {
                gatt?.sendResponse(
                    device, requestId,
                    if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_WRITE_NOT_PERMITTED,
                    offset, null,
                )
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor,
        ) {
            val on = synchronized(lock) { device.address in subscribers }
            val v = if (on) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            gatt?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, v)
        }
    }

    // The phone's Bluetooth name before start() replaced it. Restored in stop().
    private var savedAdapterName: String? = null

    fun start() {
        // The advertised local name comes from the adapter name. Keep the phone's own name for stop().
        if (savedAdapterName == null) savedAdapterName = adapter.name
        adapter.name = BLE_NAME
        val server = manager.openGattServer(context, callback)
        val notify = BluetoothGattCharacteristic(
            NOTIFY_UUID, BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ,
        ).apply {
            addDescriptor(
                BluetoothGattDescriptor(CCCD_UUID, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE),
            )
        }
        val write = BluetoothGattCharacteristic(
            WRITE_UUID, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE,
        ).apply { writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT }
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(write)
            addCharacteristic(notify)
        }
        server.addService(service)
        gatt = server
        notifyChar = notify
        startAdvertising()
        update { copy(running = true, multiplier = script.multiplier) }
        tickJob = scope.launch { tickLoop() }
    }

    fun stop() {
        tickJob?.cancel()
        keyOffJob?.cancel()
        stopAdvertising()
        gatt?.close()
        gatt = null
        savedAdapterName?.let { adapter.name = it }
        savedAdapterName = null
        synchronized(lock) { connected.clear(); subscribers.clear() }
        DashSimState.ui.value = UiState()
    }

    /** Disconnect the client and stop advertising for [KEY_OFF_MS]. */
    fun keyOff() {
        keyOffJob?.cancel()
        update { copy(keyedOff = true) }
        stopAdvertising()
        synchronized(lock) { connected.values.toList() }.forEach { gatt?.cancelConnection(it) }
        keyOffJob = scope.launch {
            delay(KEY_OFF_MS)
            update { copy(keyedOff = false) }
            startAdvertising()
        }
    }

    fun toggleDropout() = update { copy(dropout = !dropout) }
    fun toggleSilence() = update { copy(silence = !silence) }

    fun setMultiplier(m: Int) {
        script.multiplier = m
        update { copy(multiplier = script.multiplier) }
    }

    private fun startAdvertising() {
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        adapter.bluetoothLeAdvertiser?.startAdvertising(settings, data, advertiseCallback)
            ?: update { copy(error = "no BLE advertiser (is Bluetooth on?)") }
    }

    private fun stopAdvertising() {
        adapter.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        update { copy(advertising = false) }
    }

    private suspend fun tickLoop() {
        var last = SystemClock.elapsedRealtime()
        var sinceNotify = 0L
        while (true) {
            delay(TICK_MS)
            val now = SystemClock.elapsedRealtime()
            val dt = now - last
            last = now
            script.advance(dt)
            sinceNotify += dt
            if (sinceNotify < NOTIFY_PERIOD_MS / script.multiplier) continue
            sinceNotify = 0
            val s = ui()
            if (s.silence || s.dropout || s.keyedOff) continue
            notifyFrame(script.frame().raw!!)
        }
    }

    private fun notifyFrame(bytes: ByteArray) {
        val server = gatt ?: return
        val ch = notifyChar ?: return
        val targets = synchronized(lock) { subscribers.mapNotNull { connected[it] } }
        for (d in targets) {
            if (Build.VERSION.SDK_INT >= 33) {
                server.notifyCharacteristicChanged(d, ch, false, bytes)
            } else {
                @Suppress("DEPRECATION")
                ch.value = bytes
                @Suppress("DEPRECATION")
                server.notifyCharacteristicChanged(d, ch, false)
            }
        }
        if (targets.isNotEmpty()) update { copy(sent = sent + 1) }
    }

    private fun record(bytes: ByteArray) {
        val hex = bytes.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
        val entry = try {
            val f = decodeFrame(bytes)
            Received(System.currentTimeMillis(), f::class.simpleName ?: "?", f.toString().replace(RAW_FIELD, "raw=…"), hex)
        } catch (e: IllegalArgumentException) {
            Received(System.currentTimeMillis(), "?", "undecodable: ${e.message}", hex)
        }
        update { copy(received = (listOf(entry) + received).take(MAX_RECEIVED)) }
    }

    private fun publishClients() = update {
        copy(clients = connected.keys.toList(), subscribed = subscribers.isNotEmpty())
    }

    private fun ui() = DashSimState.ui.value
    private fun update(f: UiState.() -> UiState) = DashSimState.ui.update(f)

    companion object {
        const val BLE_NAME = "SBM11SIM0001"
        const val KEY_OFF_MS = 10_000L
        const val NOTIFY_PERIOD_MS = 5_000L
        const val TICK_MS = 50L
        const val MAX_RECEIVED = 200
        private val RAW_FIELD = Regex("""raw=\[B@\w+""")
        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
