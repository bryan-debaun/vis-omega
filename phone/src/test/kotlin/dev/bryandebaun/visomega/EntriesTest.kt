package dev.bryandebaun.visomega

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EntriesTest {
    private val chicago = ZoneId.of("America/Chicago")

    @Test
    fun `the same reading always gets the same id`() {
        assertEquals(Entries.id("sleep", "abc"), Entries.id("sleep", "abc"))
        assertNotEquals(Entries.id("workout", "abc", "minutes"), Entries.id("workout", "abc", "distance"))
    }

    @Test
    fun `the hub can work out a workout's id to correct it`() {
        // hub.test.ts checks the same one.
        assertEquals("86486421-422d-3dfc-976f-e1f469c42b50", Entries.id("workout", "a-workout", "minutes"))
    }

    @Test
    fun `ids are UUIDs, which the hub requires`() {
        val uuid = Regex("^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
        assertTrue(uuid.matches(Entries.id("steps", "2026-12-20", 8000)))
    }

    @Test
    fun `a new step total for the same day is a new entry`() {
        assertNotEquals(Entries.id("steps", "2026-12-20", 8000), Entries.id("steps", "2026-12-20", 8400))
    }

    @Test
    fun `kilograms become pounds to one decimal`() {
        assertEquals(187.4, Entries.pounds(85.0), 0.0)
    }

    @Test
    fun `past days of steps are dated to their last second, today to now`() {
        val now = Instant.parse("2026-12-20T18:00:00Z")
        assertEquals(
            Instant.parse("2026-12-20T05:59:59Z"),
            Entries.stepsTime(LocalDate.parse("2026-12-19"), chicago, now),
        )
        assertEquals(now, Entries.stepsTime(LocalDate.parse("2026-12-20"), chicago, now))
    }

    @Test
    fun `sources get short names`() {
        assertEquals("fitbit", Entries.source("com.fitbit.FitbitMobile"))
        assertEquals("phone", Entries.source("com.android.healthconnect.phone.j768ef3f4"))
        assertEquals("com.example.scale", Entries.source("com.example.scale"))
    }

    @Test
    fun `only numbers above zero are sent`() {
        assertTrue(Entries.usable(1.0))
        assertFalse(Entries.usable(0.0))
        assertFalse(Entries.usable(null))
        assertFalse(Entries.usable(Double.NaN))
    }
}
