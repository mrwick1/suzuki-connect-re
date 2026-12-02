package dev.mrwick.redline.dashtext

import java.text.Normalizer

/**
 * Fits text into a dash text field.
 *
 * Output is ASCII only. Accents lose their marks. Other non-ASCII is dropped.
 * hypothesis: the dash shows ASCII only. Not measured (GAP-38, GAP-40).
 * Field limits come from `docs/oem-behavior.md` section 11, not from the dash.
 */
object DashText {

    /** Fixed alert text for W5-4. Fits the 18-char a534 name field. */
    const val WARMED_UP = "WARMED UP"

    /** Fixed alert text for W5-4. Fits the 18-char a534 name field. */
    const val ENGINE_HOT = "ENGINE HOT"

    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val WHITESPACE = Regex("[\\s\\p{Z}]+")
    private val NON_PRINTABLE_OR_NON_ASCII = Regex("[^\\x20-\\x7E]")
    private val SPACE_RUN = Regex(" +")

    /** Letters that NFD does not split into a base letter and a mark. hypothesis: these ASCII spellings are acceptable on the dash. */
    private val TRANSLITERATE = mapOf(
        'ß' to "ss", 'Æ' to "AE", 'æ' to "ae", 'Ø' to "O", 'ø' to "o",
        'Đ' to "D", 'đ' to "d", 'Ł' to "L", 'ł' to "l",
    )

    /** Street words and their short forms. Longest source word first, so the list is applied in that order. */
    private val ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
        "Road" to "Rd", "Street" to "St", "Main" to "Mn", "Cross" to "Crs",
        "Junction" to "Jn", "Circle" to "Cir", "Layout" to "Lyt", "Nagar" to "Ngr",
        "Avenue" to "Ave", "North" to "N", "South" to "S", "East" to "E", "West" to "W",
    )
        .sortedByDescending { it.first.length }
        .map { (word, short) -> Regex("\\b$word\\b", RegexOption.IGNORE_CASE) to short }

    /**
     * Returns ASCII text of at most [maxBytes] bytes. Output is ASCII, so bytes equal chars.
     * Abbreviates street words one at a time, and stops once the text fits. Cuts the tail last.
     */
    fun fit(text: String, maxBytes: Int): String {
        require(maxBytes >= 0) { "maxBytes must be >= 0, was $maxBytes" }
        var out = toAscii(text)
        for ((word, short) in ABBREVIATIONS) {
            if (out.length <= maxBytes) break
            out = word.replace(out, short)
        }
        return out.take(maxBytes).trimEnd()
    }

    private fun toAscii(text: String): String {
        val plain = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .map { TRANSLITERATE[it] ?: it.toString() }
            .joinToString("")
        return plain
            .replace(WHITESPACE, " ")
            .replace(NON_PRINTABLE_OR_NON_ASCII, "")
            .replace(SPACE_RUN, " ")
            .trim()
    }
}
