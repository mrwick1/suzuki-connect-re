package dev.mrwick.redline.nav

import android.content.Context
import android.util.Log
import java.io.File

object ManeuverMap {

    /**
     * Default cluster byte for "show a forward arrow / generic". Equal to the
     * cluster byte the OEM produces for Mappls ID 7 (straight/head). Used by
     * downstream consumers ([IdleClockGenerator], [WelcomeFrame]) that don't
     * have a Mappls ID and just need a renderable cluster byte.
     */
    const val DEFAULT_CLUSTER_BYTE = 8 // = ClusterIcon.STRAIGHT.byte (docs/oem-behavior.md §3.4)

    /**
     * Cluster byte for "no real maneuver" — `0x2e` ('.'). The OEM app forces this
     * into the a531 maneuver slot when there's no active navigation (degraded /
     * idle), and the cluster renders no arrow for it (NOTES.md §maneuver table,
     * DISCOVERIES.md 2026-05-23 "A0.D() forces 46 when status not in {1,3,5}").
     * Used for the idle clock / welcome so they don't draw a misleading turn
     * arrow when nothing is being navigated.
     *
     * HYPOTHESIS (to verify on-bike via ManeuverSweep): renders blank, not a
     * literal "." glyph.
     */
    // Source: docs/oem-behavior.md §3.2 (byte-46 swap, NOTES-ONLY (code, wire)); the doc §3.4
    // also lists byte 46 as the default-branch output for Mappls ID 58.
    const val NO_MANEUVER_BYTE = 46

    // -----------------------------------------------------------------------
    // Perceptual-hash table — empirically populated at runtime by
    // [ManeuverClassifier]. Survives process restarts via [initPersistence].
    // -----------------------------------------------------------------------

    private const val TAG = "ManeuverMap"

    /**
     * Filename inside `Context.filesDir` used to persist the hash table.
     * One entry per line: `<hex-hash> <maneuver-id>`. Newest-write-wins.
     */
    internal const val PERSIST_FILENAME = "maneuver_hash_table.tsv"

    // Synchronized via the object's monitor (all accesses go through the object).
    private val bitmapHashToManeuver: MutableMap<Long, Int> = HashMap()

    // File handle becomes non-null after initPersistence(); writes are best-effort
    // append-only so the table survives process death. Null in unit tests.
    @Volatile
    private var persistFile: File? = null

    /**
     * Wire the persisted hash-table file. Idempotent. Safe to call once per
     * application lifetime — e.g. from `Application.onCreate` or the service's
     * `onCreate`. Loads any previously-saved entries into memory.
     *
     * No-op (with a debug log) if persistence was already initialized to the
     * same directory.
     *
     * ASSUMED: `Context.filesDir` is writable and persistent; this matches all
     * Android documentation but a few mis-configured ROMs disagree.
     */
    @Synchronized
    fun initPersistence(context: Context) {
        val file = File(context.filesDir, PERSIST_FILENAME)
        if (persistFile?.absolutePath == file.absolutePath) {
            Log.d(TAG, "initPersistence: already wired to ${file.absolutePath}")
            return
        }
        persistFile = file
        loadFromDisk(file)
    }

    /**
     * Register a perceptual hash -> maneuver-id mapping. Persists the new
     * entry to disk if [initPersistence] has been called.
     *
     * Same hash registered with a different id overwrites the prior mapping
     * in-memory and appends a new line on disk (loader uses last-write-wins).
     */
    @Synchronized
    fun registerBitmapHash(hash: Long, maneuverId: Int) {
        val prior = bitmapHashToManeuver.put(hash, maneuverId)
        if (prior == maneuverId) return
        appendToDisk(hash, maneuverId)
    }

    /** Look up a perceptual hash; returns `null` when no mapping is known. */
    @Synchronized
    fun fromBitmapHash(hash: Long): Int? = bitmapHashToManeuver[hash]

    /**
     * Hamming-tolerant nearest-neighbour lookup. Scans the full table
     * (O(n), n bounded by the small set of distinct Maps turn icons —
     * couple dozen at most), returns the id of the closest hash whose
     * distance is `<= tolerance`, or null if nothing is close enough.
     *
     * Used by [ManeuverClassifier] so anti-aliased / color-variant renders
     * of the same icon still resolve.
     */
    @Synchronized
    fun fromBitmapHashNearest(hash: Long, tolerance: Int): Int? {
        if (bitmapHashToManeuver.isEmpty()) return null
        var bestId: Int? = null
        var bestDist = Int.MAX_VALUE
        for ((k, v) in bitmapHashToManeuver) {
            val d = BitmapHasher.hammingDistance(hash, k)
            if (d < bestDist) {
                bestDist = d
                bestId = v
            }
        }
        return if (bestDist <= tolerance) bestId else null
    }

    /** Test-only: drop in-memory table and detach persistence. */
    @Synchronized
    internal fun resetForTest() {
        bitmapHashToManeuver.clear()
        persistFile = null
    }

    /** Test-only: snapshot of the current in-memory table size. */
    @Synchronized
    internal fun bitmapHashTableSizeForTest(): Int = bitmapHashToManeuver.size

    // ---- persistence internals -------------------------------------------

    private fun loadFromDisk(file: File) {
        if (!file.exists()) return
        try {
            file.bufferedReader().useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split('\t', ' ', limit = 2)
                    if (parts.size != 2) continue
                    val hash = parts[0].toLongOrNull(16) ?: continue
                    val id = parts[1].trim().toIntOrNull() ?: continue
                    // Last-write-wins: later lines for the same hash overwrite earlier ones.
                    bitmapHashToManeuver[hash] = id
                }
            }
            Log.i(TAG, "Loaded ${bitmapHashToManeuver.size} bitmap-hash entries from ${file.name}")
        } catch (t: Throwable) {
            // Persistence is best-effort; never fail the app over a corrupt cache file.
            Log.w(TAG, "Failed to load hash table from ${file.name}: $t")
        }
    }

    private fun appendToDisk(hash: Long, maneuverId: Int) {
        val file = persistFile ?: return
        try {
            file.appendText("${java.lang.Long.toHexString(hash)}\t$maneuverId\n")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to persist hash entry: $t")
        }
    }

    // ------------------------------------------------------------------
    // Stage 2: Mappls maneuver ID -> Suzuki cluster byte.
    //
    // Ported verbatim from the if-chain in A0.C() at jadx-retry/.../A0.java:458.
    // The Mappls SDK populates an internal maneuverID (0..75) into AdviseInfo.f;
    // A0.C() then translates that to the byte that is actually written to a531
    // byte 2. The two integers are not the same — see the design spec for
    // background.
    //
    // Default branch covers all bikes except {e-ACCESS, Access-TFT Edition,
    // Burgman Street-TFT Edition, Access} and anything whose BTID contains
    // "SBS51". Our Gixxer SF 150 falls in the default branch.
    // ------------------------------------------------------------------

    private val BURGMAN_LIKE_MODELS = setOf(
        "e-ACCESS",
        "Access-TFT Edition",
        "Burgman Street-TFT Edition",
        "Access",
    )

    /**
     * Translate a Mappls maneuver ID to the cluster byte that goes in a531 byte 2.
     *
     * @param mapplsId the Mappls maneuver ID (typically 0..75) from
     *     [com.mappls.sdk.navigation.model.a.f]
     * @param vehicleModel the bike's vehicle_name (as the OEM stored it after
     *     pairing); null means use the default branch (Gixxer behavior).
     * @param btid the bike's Bluetooth device ID (as the OEM stored it after
     *     pairing); null means it doesn't trigger the SBS51 branch. The OEM
     *     treats any BTID containing "SBS51" the same as the Burgman-like
     *     vehicle-name set for Mappls IDs 58 and 74.
     * @return cluster byte 1..52, or null if the Mappls ID has no defined
     *     translation. Null means "leave the cluster showing whatever glyph it
     *     was last sent" — matches the OEM behavior of leaving e0 untouched in
     *     the fallthrough branches.
     */
    fun mapplsIdToClusterByte(mapplsId: Int, vehicleModel: String?, btid: String? = null): Int? {
        // OEM checks BOTH conditions (A0.java:646 + :660): vehicleModel in the
        // special-cased set OR BTID containing "SBS51". The two are independent
        // — some bikes match one but not the other.
        val isBurgmanLike = (vehicleModel != null && vehicleModel in BURGMAN_LIKE_MODELS) ||
            (btid != null && btid.contains("SBS51"))
        val icon = when (mapplsId) {
            58 -> if (isBurgmanLike) ClusterIcon.EXIT_VARIANT_44 else ClusterIcon.ROUNDABOUT_VARIANT_46
            74 -> if (isBurgmanLike) ClusterIcon.MOTORWAY_EXIT_LEFT else ClusterIcon.EXIT_VARIANT_44
            else -> MAPPLS_ID_TO_ICON[mapplsId]
        }
        return icon?.byte
    }

    /**
     * Mappls ID -> icon, default branch. docs/oem-behavior.md §3.4 (NOTES-ONLY
     * (code): `A0.C` if-chain). IDs 58 and 74 depend on the model and are handled
     * in [mapplsIdToClusterByte]. IDs with no entry leave the last glyph unchanged.
     */
    private val MAPPLS_ID_TO_ICON: Map<Int, ClusterIcon> = mapOf(
        0 to ClusterIcon.TURN_LEFT,
        1 to ClusterIcon.SLIGHT_LEFT,
        2 to ClusterIcon.SHARP_LEFT,
        3 to ClusterIcon.TURN_RIGHT,
        4 to ClusterIcon.SLIGHT_RIGHT,
        5 to ClusterIcon.SHARP_RIGHT,
        6 to ClusterIcon.U_TURN_LEFT,
        7 to ClusterIcon.STRAIGHT,
        8 to ClusterIcon.POSITION_DOT,
        9 to ClusterIcon.POSITION_DOT,
        10 to ClusterIcon.POSITION_DOT,
        11 to ClusterIcon.KEEP_LEFT,
        12 to ClusterIcon.KEEP_RIGHT,
        13 to ClusterIcon.T_JUNCTION_LEFT,
        14 to ClusterIcon.T_JUNCTION_RIGHT,
        15 to ClusterIcon.FORK_LEFT,
        16 to ClusterIcon.FORK_RIGHT,
        17 to ClusterIcon.EXIT_LEFT,
        18 to ClusterIcon.EXIT_RIGHT,
        19 to ClusterIcon.MERGE_LEFT,
        20 to ClusterIcon.MERGE_RIGHT,
        21 to ClusterIcon.STRAIGHT_CROSSBAR,
        22 to ClusterIcon.U_TURN_WIDE_LEFT,
        23 to ClusterIcon.SLIGHT_LEFT_RAMP,
        24 to ClusterIcon.U_TURN_WIDE_RIGHT,
        25 to ClusterIcon.SLIGHT_RIGHT_RAMP,
        26 to ClusterIcon.FORK_LEFT,
        27 to ClusterIcon.FORK_LEFT,
        28 to ClusterIcon.FORK_LEFT,
        30 to ClusterIcon.FORK_RIGHT,
        31 to ClusterIcon.FORK_RIGHT,
        41 to ClusterIcon.U_TURN_RIGHT,
        50 to ClusterIcon.DEPART_N,
        51 to ClusterIcon.DEPART_NE,
        52 to ClusterIcon.DEPART_E,
        53 to ClusterIcon.DEPART_SE,
        54 to ClusterIcon.DEPART_S,
        55 to ClusterIcon.DEPART_SW,
        56 to ClusterIcon.DEPART_W,
        57 to ClusterIcon.DEPART_NW,
        59 to ClusterIcon.ROUNDABOUT_VARIANT_47,
        60 to ClusterIcon.ROUNDABOUT_VARIANT_48,
        61 to ClusterIcon.ROUNDABOUT_VARIANT_49,
        62 to ClusterIcon.ROUNDABOUT_VARIANT_50,
        63 to ClusterIcon.ROUNDABOUT_VARIANT_51,
        64 to ClusterIcon.ROUNDABOUT_VARIANT_52,
        65 to ClusterIcon.ROUNDABOUT_VARIANT_20,
        66 to ClusterIcon.ROUNDABOUT_VARIANT_21,
        67 to ClusterIcon.ROUNDABOUT_VARIANT_22,
        68 to ClusterIcon.ROUNDABOUT_VARIANT_23,
        69 to ClusterIcon.ROUNDABOUT_VARIANT_24,
        70 to ClusterIcon.ROUNDABOUT_VARIANT_25,
        71 to ClusterIcon.ROUNDABOUT_VARIANT_26,
        72 to ClusterIcon.ROUNDABOUT_GENERIC,
        73 to ClusterIcon.MOTORWAY_EXIT_LEFT,
        75 to ClusterIcon.MOTORWAY_EXIT_RIGHT,
    )
}

/**
 * Cluster maneuver byte (a531 byte 2) keyed by meaning. Byte values:
 * docs/oem-behavior.md §3.4 (NOTES-ONLY (code): `A0.C`). Names are our reading
 * of the phone-side icons, not OEM labels, and glyphs are not verified on the
 * bike (§3.3). Roundabout rows carry no rotation label in the doc, so they are
 * named by byte.
 */
enum class ClusterIcon(val byte: Int) {
    TURN_LEFT(1),
    SLIGHT_LEFT(2),
    SHARP_LEFT(3),
    TURN_RIGHT(4),
    SLIGHT_RIGHT(5),
    SHARP_RIGHT(6),
    U_TURN_LEFT(7),
    STRAIGHT(8),
    POSITION_DOT(9),
    MOTORWAY_EXIT_RIGHT(10),
    KEEP_LEFT(11),
    KEEP_RIGHT(12),
    T_JUNCTION_LEFT(13),
    T_JUNCTION_RIGHT(14),
    DEPART_SE(15),
    DEPART_S(16),
    DEPART_SW(17),
    DEPART_W(18),
    DEPART_NW(19),
    ROUNDABOUT_VARIANT_20(20),
    ROUNDABOUT_VARIANT_21(21),
    ROUNDABOUT_VARIANT_22(22),
    ROUNDABOUT_VARIANT_23(23),
    ROUNDABOUT_VARIANT_24(24),
    ROUNDABOUT_VARIANT_25(25),
    ROUNDABOUT_VARIANT_26(26),
    MERGE_LEFT(27),
    MERGE_RIGHT(28),
    EXIT_LEFT(29),
    EXIT_RIGHT(30),
    FORK_LEFT(31),
    FORK_RIGHT(32),
    STRAIGHT_CROSSBAR(33),
    U_TURN_WIDE_LEFT(34),
    SLIGHT_LEFT_RAMP(35),
    U_TURN_WIDE_RIGHT(36),
    SLIGHT_RIGHT_RAMP(37),
    MOTORWAY_EXIT_LEFT(38),
    U_TURN_RIGHT(39),
    DEPART_N(40),
    DEPART_NE(41),
    DEPART_E(42),
    /** Byte 44 has two sources: Mappls 74 (default) and Mappls 58 (Burgman-like), §3.4. */
    EXIT_VARIANT_44(44),
    ROUNDABOUT_GENERIC(45),
    ROUNDABOUT_VARIANT_46(46),
    ROUNDABOUT_VARIANT_47(47),
    ROUNDABOUT_VARIANT_48(48),
    ROUNDABOUT_VARIANT_49(49),
    ROUNDABOUT_VARIANT_50(50),
    ROUNDABOUT_VARIANT_51(51),
    ROUNDABOUT_VARIANT_52(52),
    ;
}
