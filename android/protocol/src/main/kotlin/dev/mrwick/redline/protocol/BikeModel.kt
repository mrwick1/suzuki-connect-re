package dev.mrwick.redline.protocol

/**
 * Dash model parsed from the 12-char BLE name.
 *
 * DECOMP (OEM app, NOTES.md); only BM11 SUM is CAP-verified on our bike.
 *
 * Char at index 1 is the family letter ('A', 'B', 'C'). Chars 1..4 form the model code (e.g. `BM11`).
 * Family A uses the INVERTED checksum; families B and C use SUM.
 */
data class BikeModel(
    val family: Char,
    val modelCode: String,
    val model: String?,
    val checksumMode: ChecksumMode,
) {
    companion object {
        private val KNOWN: Map<String, String> = mapOf(
            "BM01" to "V-Strom SX",
            "BM11" to "Gixxer / Gixxer SF",
            "BM21" to "Gixxer 250 family",
            "BM22" to "Gixxer 250 family",
            "BS11" to "Burgman Street",
            "BS12" to "Burgman Street",
            "BS51" to "Burgman Street",
            "BS21" to "Avenis",
            "BS22" to "Avenis",
            "BS31" to "Burgman Street EX",
            "BS32" to "Burgman Street EX",
            "AS01" to "Access 125",
            "AS02" to "Access 125",
            "AS11" to "Burgman Street",
            "AS12" to "Burgman Street",
            "AS21" to "Access",
        )

        private fun lookup(code: String): String? = KNOWN[code] ?: when {
            code.startsWith("BS4") -> "Access"
            code.startsWith("CS0") -> "Access TFT"
            code.startsWith("CS1") -> "Burgman Street TFT"
            code.startsWith("CE") -> "e-ACCESS"
            else -> null
        }

        /** Parse a dash BLE name; null when it is not 12 chars or the family letter is not A/B/C. */
        fun parse(bleName: String): BikeModel? {
            if (bleName.length != 12) return null
            val family = bleName[1]
            if (family !in 'A'..'C') return null
            val code = bleName.substring(1, 5)
            return BikeModel(
                family = family,
                modelCode = code,
                model = lookup(code),
                checksumMode = if (family == 'A') ChecksumMode.INVERTED else ChecksumMode.SUM,
            )
        }
    }
}
