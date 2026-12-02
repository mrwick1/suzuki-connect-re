package dev.mrwick.redline.ble.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceWatchdogTest {
    private var now = 0L
    private val wd = SilenceWatchdog({ now })

    @Test
    fun `never silent before Ready`() {
        now = 1_000_000
        assertFalse(wd.isSilent())
        assertNull(wd.remainingMs())
    }

    @Test
    fun `silent exactly at 20 s after Ready`() {
        wd.onReady()
        now = 19_999
        assertFalse(wd.isSilent())
        now = 20_000
        assertTrue(wd.isSilent())
    }

    @Test
    fun `a frame 7 restarts the window`() {
        wd.onReady()
        now = 15_000
        wd.onFrame7()
        now = 34_999
        assertFalse(wd.isSilent())
        now = 35_000
        assertTrue(wd.isSilent())
    }

    @Test
    fun `5 s cadence never trips it`() {
        wd.onReady()
        repeat(100) { now += 5_000; assertFalse(wd.isSilent()); wd.onFrame7() }
    }

    @Test
    fun `leaving Ready stops it and frames outside Ready are ignored`() {
        wd.onReady()
        wd.onNotReady()
        now = 100_000
        assertFalse(wd.isSilent())
        wd.onFrame7()
        assertFalse(wd.isSilent())
        assertNull(wd.remainingMs())
    }

    @Test
    fun `remainingMs counts down to zero`() {
        wd.onReady()
        now = 5_000
        assertEquals(15_000L, wd.remainingMs())
        now = 30_000
        assertEquals(0L, wd.remainingMs())
    }
}
