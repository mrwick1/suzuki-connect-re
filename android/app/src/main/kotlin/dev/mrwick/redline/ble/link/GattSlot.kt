package dev.mrwick.redline.ble.link

/**
 * Holds the one live GATT object. Never reuses it: a new connect always closes the old one first.
 * Generic so a JVM test can use a fake instead of `BluetoothGatt`.
 */
class GattSlot<G : Any>(private val close: (G) -> Unit) {
    private var current: G? = null

    val value: G? get() = synchronized(this) { current }

    /** Close the old object, if any, then store the one [create] returns. */
    fun connectFresh(create: () -> G): G = synchronized(this) {
        dropLocked()
        create().also { current = it }
    }

    /** Close the held object and clear the reference. Returns false if there was none. Never throws. */
    fun drop(): Boolean = synchronized(this) { dropLocked() }

    private fun dropLocked(): Boolean {
        val old = current ?: return false
        current = null
        try { close(old) } catch (_: Throwable) { /* closing a dead GATT can throw; the reference is gone either way */ }
        return true
    }
}
