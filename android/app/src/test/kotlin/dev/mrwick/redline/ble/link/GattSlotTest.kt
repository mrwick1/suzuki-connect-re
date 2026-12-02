package dev.mrwick.redline.ble.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GattSlotTest {
    private class FakeGatt(val id: Int) { var closed = 0 }

    private val slot = GattSlot<FakeGatt> { it.closed++ }

    @Test
    fun `connectFresh closes the old gatt before creating the new one`() {
        val events = mutableListOf<String>()
        val s = GattSlot<FakeGatt> { events += "close${it.id}" }
        s.connectFresh { events += "create1"; FakeGatt(1) }
        s.connectFresh { events += "create2"; FakeGatt(2) }
        assertEquals(listOf("create1", "close1", "create2"), events)
        assertEquals(2, s.value!!.id)
    }

    @Test
    fun `every attempt gets a new object, never the old one`() {
        val a = slot.connectFresh { FakeGatt(1) }
        val b = slot.connectFresh { FakeGatt(2) }
        assertNotSame(a, b)
        assertEquals(1, a.closed)
        assertEquals(0, b.closed)
    }

    @Test
    fun `drop closes once, clears the reference, and is idempotent`() {
        val g = slot.connectFresh { FakeGatt(1) }
        assertTrue(slot.drop())
        assertNull(slot.value)
        assertFalse(slot.drop())
        assertEquals(1, g.closed)
    }

    @Test
    fun `a close that throws still clears the reference`() {
        val s = GattSlot<FakeGatt> { error("dead gatt") }
        s.connectFresh { FakeGatt(1) }
        assertTrue(s.drop())
        assertNull(s.value)
    }

    @Test
    fun `value returns the held object`() {
        val g = slot.connectFresh { FakeGatt(1) }
        assertSame(g, slot.value)
    }
}
