package dev.mrwick.redline.protocol

import kotlin.math.max
import kotlin.math.min

/**
 * a537 — bike -> phone telemetry, sent ~every 5 seconds.
 *
 * Layout:
 *   bytes 2-4    speed_kmh (3 ASCII digits)
 *   bytes 5-10   odometer_km (6 ASCII digits)
 *   bytes 11-16  trip_a_km (6 ASCII digits, XXXXX.X with implicit decimal)
 *   bytes 17-22  trip_b_km (same)
 *   byte 23      constant 0x4E ('N') across all observed frames
 *   byte 24      fuel bars ('1'-'6' for petrol; 0x00 / other = unknown)
 *   byte 25      raw byte, behaves like engine temperature ([engineTempC]);
 *                bytes 26-27 are 0xFF 0xFF in every observed frame
 */
data class TelemetryFrame(
    val speedKmh: Int,
    val odometerKm: Int,
    val tripAKm: Double,
    val tripBKm: Double,
    val fuelBars: Int?,
    /** Byte 25 of the frame, 0..255. Always set. */
    val rawByte25: Int,
    val byte23: Int = 0x4E,
    override val raw: ByteArray? = null,
) : Frame {

    init {
        require(rawByte25 in 0..255) { "rawByte25 out of range: $rawByte25" }
    }

    /** Bytes 23..27 of the decoded frame (copy); empty when [raw] is null. */
    val rawTail: ByteArray
        get() = raw?.copyOfRange(23, 28) ?: ByteArray(0)

    /**
     * Engine temperature reading: [rawByte25] when bytes 26-27 are 0xFF 0xFF and byte 25 is
     * not 0xFF (0xFF = no data), else null. A frame without [raw] encodes 0xFF 0xFF in
     * bytes 26-27, so it counts as 0xFF 0xFF.
     *
     * Hypothesis: °C. Evidence: DISCOVERIES.md 2026-12-02.
     */
    val engineTempC: Int?
        get() {
            if (rawByte25 == 0xFF) return null
            val r = raw ?: return rawByte25
            return if (r[26] == 0xFF.toByte() && r[27] == 0xFF.toByte()) rawByte25 else null
        }

    /** Encode this frame to its 30-byte on-the-wire representation. */
    fun encode(mode: ChecksumMode = ChecksumMode.SUM): ByteArray {
        val buf = ByteArray(FRAME_LEN)
        buf[1] = FrameType.TELEMETRY.code

        // Speed: 3 ASCII digits, zero-padded.
        writeRightJustifiedAsciiInt(buf, 2, 3, speedKmh)
        // Odometer: 6 ASCII digits.
        writeRightJustifiedAsciiInt(buf, 5, 6, odometerKm)

        // Trip A/B: format "00000.0" (width=7 with 1 decimal), strip the dot, take last 6.
        val tripA = tripBytes(tripAKm)
        System.arraycopy(tripA, 0, buf, 11, 6)
        val tripB = tripBytes(tripBKm)
        System.arraycopy(tripB, 0, buf, 17, 6)

        buf[23] = (byte23 and 0xFF).toByte()

        buf[24] = if (fuelBars == null) {
            0x00.toByte()
        } else {
            (0x30 + max(0, min(6, fuelBars))).toByte()
        }

        buf[25] = rawByte25.toByte()
        // Keep bytes 26-27 of a decoded frame; a constructed frame writes the observed 0xFF padding.
        buf[26] = raw?.get(26) ?: 0xFF.toByte()
        buf[27] = raw?.get(27) ?: 0xFF.toByte()

        return finalize(buf, mode)
    }

    companion object {
        /** Decode an a537 frame; throws [IllegalArgumentException] when malformed or wrong type. */
        fun decode(frame: ByteArray, mode: ChecksumMode = ChecksumMode.SUM): TelemetryFrame {
            require(isWellFormed(frame, mode)) { "a537 frame malformed: ${frame.toHexString()}" }
            require(frame[1] == FrameType.TELEMETRY.code) {
                "not an a537 frame (type=0x${"%02x".format(frame[1].toInt() and 0xFF)})"
            }

            val speedStr = String(frame, 2, 3, Charsets.US_ASCII)
            // ASSUMED: Python uses int(...) which throws on non-digit input. We mirror via
            // toIntOrNull and fall back to 0 to be defensive — matches the odo "isdigit -> 0"
            // pattern used in the Python source for odometer and trips. Real captures are
            // always ASCII digits, so this branch shouldn't fire in practice.
            val speed = speedStr.toIntOrNull() ?: 0

            val odoStr = String(frame, 5, 6, Charsets.US_ASCII)
            val odo = if (odoStr.all { it in '0'..'9' }) odoStr.toInt() else 0

            val tripA = decodeTrip(frame, 11)
            val tripB = decodeTrip(frame, 17)

            val b24 = frame[24].toInt() and 0xFF
            val fuelBars: Int? = if (b24 in 0x31..0x36) b24 - 0x30 else null

            return TelemetryFrame(
                speedKmh = speed,
                odometerKm = odo,
                tripAKm = tripA,
                tripBKm = tripB,
                fuelBars = fuelBars,
                rawByte25 = frame[25].toInt() and 0xFF,
                byte23 = frame[23].toInt() and 0xFF,
                raw = frame.copyOf(),
            )
        }

        private fun decodeTrip(frame: ByteArray, start: Int): Double {
            val s = String(frame, start, 6, Charsets.US_ASCII)
            if (s.length != 6 || !s.all { it in '0'..'9' }) return 0.0
            return (s.substring(0, 5) + "." + s.substring(5)).toDouble()
        }

        /** Format a trip distance (XXXXX.X) as a 6-byte ASCII slice with the dot stripped. */
        private fun tripBytes(t: Double): ByteArray {
            val clamped = max(0.0, min(99999.9, t))
            // Python f"{t:07.1f}" → e.g. 1.5 → "00001.5"; strip "." → "000015"; take last 6 → "000015".
            // For values up to 99999.9 the width-7 format always gives exactly 7 chars including ".".
            val s = "%07.1f".format(clamped).replace(".", "")
            return s.takeLast(6).toByteArray(Charsets.US_ASCII)
        }

        /** Right-justify [value] as ASCII digits in [width] bytes, zero-padded. */
        private fun writeRightJustifiedAsciiInt(buf: ByteArray, offset: Int, width: Int, value: Int) {
            // Match Python _ascii(): convert to string, rjust with '0', take last `width` if longer.
            var s = value.toString().padStart(width, '0')
            if (s.length > width) s = s.takeLast(width)
            val bytes = s.toByteArray(Charsets.US_ASCII)
            System.arraycopy(bytes, 0, buf, offset, width)
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TelemetryFrame) return false
        return speedKmh == other.speedKmh &&
            odometerKm == other.odometerKm &&
            tripAKm == other.tripAKm &&
            tripBKm == other.tripBKm &&
            fuelBars == other.fuelBars &&
            rawByte25 == other.rawByte25 &&
            byte23 == other.byte23 &&
            ((raw == null && other.raw == null) || (raw != null && other.raw != null && raw.contentEquals(other.raw)))
    }

    override fun hashCode(): Int {
        var result = speedKmh
        result = 31 * result + odometerKm
        result = 31 * result + tripAKm.hashCode()
        result = 31 * result + tripBKm.hashCode()
        result = 31 * result + (fuelBars ?: 0)
        result = 31 * result + rawByte25
        result = 31 * result + byte23
        result = 31 * result + (raw?.contentHashCode() ?: 0)
        return result
    }
}
