package dev.mrwick.redline.dashtext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DashTextTest {

    // (input, maxBytes, expected)
    private val rows = listOf(
        // Fits as is: no change, no abbreviation.
        Triple("Hello", 20, "Hello"),
        Triple("Circle Layout", 20, "Circle Layout"),
        // Accents are removed. Other non-ASCII is dropped (hypothesis, GAP-38, GAP-40).
        Triple("Café Señor", 20, "Cafe Senor"),
        Triple("Straße Ørsted", 20, "Strasse Orsted"),
        Triple("漢字 Road", 20, "Road"),
        Triple("A\u0000B", 20, "AB"),
        // Whitespace (tab, newline, NBSP) becomes one space. Runs collapse.
        Triple("A\tB\n C", 20, "A B C"),
        Triple("A  B", 20, "A B"),
        // Abbreviations apply only when the text is too long. Fewest needed.
        Triple("12 Main Street Junction", 20, "12 Main Street Jn"),
        Triple("Raja Nagar Road", 14, "Raja Ngr Road"),
        Triple("1 North Cross Road East", 18, "1 N Crs Road East"),
        Triple("Avenue Layout Circle", 14, "Avenue Lyt Cir"),
        // Abbreviation match is case-insensitive and whole word only.
        Triple("the MAIN road", 10, "the Mn Rd"),
        Triple("Mainland Road", 10, "Mainland R"),
        // Hard cut when abbreviations are not enough. Cut trailing space.
        Triple("ABCDEFGHIJKLMNOPQRSTUVWXYZ", 18, "ABCDEFGHIJKLMNOPQR"),
        Triple("ABCDEFGHIJKLMNOPQR STUV", 19, "ABCDEFGHIJKLMNOPQR"),
        Triple("Hello World", 5, "Hello"),
        Triple("Hello", 0, ""),
        // Fixed alert strings fit the 18-char limit.
        Triple(DashText.WARMED_UP, 18, "WARMED UP"),
        Triple(DashText.ENGINE_HOT, 18, "ENGINE HOT"),
    )

    @Test
    fun fitTable() {
        for ((input, maxBytes, expected) in rows) {
            assertEquals("input=\"$input\" max=$maxBytes", expected, DashText.fit(input, maxBytes))
        }
    }

    @Test
    fun fitRejectsNegativeLimit() {
        assertThrows(IllegalArgumentException::class.java) { DashText.fit("Hello", -1) }
    }
}
