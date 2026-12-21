package dev.bryandebaun.visomega

import java.io.IOException
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NightlySyncTest {
    private fun next(now: String) = NightlySync.next(ZonedDateTime.parse(now)).toString()

    @Test
    fun `tonight, or tomorrow once 9 PM has come`() {
        assertEquals("2026-12-20T21:00-06:00[America/Chicago]", next("2026-12-20T18:51-06:00[America/Chicago]"))
        assertEquals("2026-12-21T21:00-06:00[America/Chicago]", next("2026-12-20T21:00-06:00[America/Chicago]"))
    }

    @Test
    fun `stays at 9 PM when the clocks change`() {
        assertEquals("2027-03-14T21:00-05:00[America/Chicago]", next("2027-03-13T22:00-06:00[America/Chicago]"))
    }

    @Test
    fun `tries again when the hub can't be reached at first`() = runBlocking {
        var calls = 0
        val result = NightlySync.retrying(3, 0) { if (++calls < 3) throw IOException("no hub") else "sent" }
        assertEquals("sent", result)
        assertEquals(3, calls)
    }

    @Test
    fun `gives up with the last failure`() {
        var calls = 0
        val e = assertThrows(IOException::class.java) {
            runBlocking { NightlySync.retrying(3, 0) { throw IOException("try ${++calls}") } }
        }
        assertEquals("try 3", e.message)
    }
}
