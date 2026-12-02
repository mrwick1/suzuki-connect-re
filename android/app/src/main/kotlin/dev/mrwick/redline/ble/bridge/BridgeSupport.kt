package dev.mrwick.redline.ble.bridge

/** Log tag shared by every bridge unit (same tag the service used before the split). */
internal const val BRIDGE_TAG = "BikeBridge"

// ASSUMED: Bangalore as default weather location; overridden by Settings.weatherLatitude/Longitude.
internal val DEFAULT_LATLNG = 12.97 to 77.59

/** Decode the a533 byte 22 encoding back to °C, for the idle clock generator. */
internal fun tempFromByte(b: Int): Double? {
    if (b == 0) return null
    val f = b - 115.0
    return (f - 32.0) * 5.0 / 9.0
}
