package dev.bryandebaun.visomega

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietUpdateTest {
    private val noon = LocalTime.NOON

    @Test
    fun `waits until the app has been left alone for a while`() {
        assertFalse(QuietUpdate.goodTime(open = true, awayMs = null, noon))
        assertFalse(QuietUpdate.goodTime(open = false, awayMs = 60_000, noon))
        assertTrue(QuietUpdate.goodTime(open = false, awayMs = 11 * 60_000, noon))
        // Started in the background, and never opened.
        assertTrue(QuietUpdate.goodTime(open = false, awayMs = null, noon))
    }

    @Test
    fun `stays out of the way of the 9 PM sync`() {
        assertFalse(QuietUpdate.goodTime(open = false, awayMs = null, LocalTime.of(21, 0)))
        assertFalse(QuietUpdate.goodTime(open = false, awayMs = null, LocalTime.of(21, 59)))
        assertTrue(QuietUpdate.goodTime(open = false, awayMs = null, LocalTime.of(22, 0)))
    }

    @Test
    fun `checksums are written the way the hub writes them`() {
        assertEquals("00ff0a", Updater.hex(byteArrayOf(0, -1, 10)))
    }
}
