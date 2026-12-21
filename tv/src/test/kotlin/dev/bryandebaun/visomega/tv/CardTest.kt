package dev.bryandebaun.visomega.tv

import dev.bryandebaun.visomega.v1.TrackerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardTest {
    private fun item(name: String, group: String, state: TrackerState, daysOff: Int = 0) =
        Item(name, group, state, daysOff)

    @Test
    fun `tiers follow sports cards`() {
        assertEquals(Tier.BRONZE, Tier.of(0))
        assertEquals(Tier.BRONZE, Tier.of(49))
        assertEquals(Tier.SILVER, Tier.of(50))
        assertEquals(Tier.GOLD, Tier.of(75))
        assertEquals(Tier.GOLD, Tier.of(99))
    }

    @Test
    fun `flags name the one overdue tracker, or count several`() {
        val flags = Labels.flags(
            listOf(
                item("Sleep", "Recovery", TrackerState.TRACKER_STATE_OVERDUE, 2),
                item("Heart rate variability", "Recovery", TrackerState.TRACKER_STATE_OVERDUE, 2),
                item("Weight", "Body and fuel", TrackerState.TRACKER_STATE_OVERDUE, 9),
                item("Music practice", "Mind", TrackerState.TRACKER_STATE_DUE),
                item("Workout", "Engine", TrackerState.TRACKER_STATE_DONE),
            ),
        )
        assertEquals(mapOf("Recovery" to "2 OVERDUE", "Body and fuel" to "WEIGHT 9D"), flags)
    }

    @Test
    fun `long tracker names go by their initials`() {
        assertEquals("HRV", Labels.tag("Heart rate variability"))
        assertEquals("RHR", Labels.tag("Resting heart rate"))
        assertEquals("MUSIC", Labels.tag("Music practice"))
    }

    @Test
    fun `groups get short labels, new ones included`() {
        assertEquals("BOD", Labels.abbreviation("Body and fuel"))
        assertEquals("MND", Labels.abbreviation("Mind"))
        assertEquals("CRA", Labels.abbreviation("Craft"))
        assertEquals("BODY", Labels.short("Body and fuel"))
    }

    @Test
    fun `dates read like a scoreboard`() {
        assertEquals("SUNDAY · DEC 20", Labels.date("2026-12-20"))
        assertEquals("", Labels.date(""))
    }

    @Test
    fun `wrap keeps whole words inside the width`() {
        val measure = { s: String -> s.length.toFloat() }
        assertEquals(listOf("one two", "three", "four"), Labels.wrap("one two three four", 8f, measure))
        assertEquals(listOf("unbreakable"), Labels.wrap("unbreakable", 4f, measure))
    }

    @Test
    fun `the beat swells twice, then rests`() {
        assertEquals(1f, Motion.beat(0f), 0.0001f)
        assertEquals(1.035f, Motion.beat(0.10f), 0.0001f)
        assertEquals(1.018f, Motion.beat(0.32f), 0.0001f)
        assertEquals(1f, Motion.beat(0.8f), 0.0001f)
        assertEquals(1017L, Motion.beatMs(59.0))
        assertEquals(1000L, Motion.beatMs(0.0)) // No reading yet.
    }

    @Test
    fun `the colour cycle never passes through yellow or orange`() {
        for (ms in 0L until 2 * Motion.SWEEP_MS step 50) {
            val c = Motion.color(ms)
            val hue = hue((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
            assertTrue("hue $hue at $ms ms", hue !in 25f..80f)
        }
    }

    private fun hue(r: Int, g: Int, b: Int): Float {
        val max = maxOf(r, g, b).toFloat()
        val min = minOf(r, g, b).toFloat()
        if (max == min) return 0f
        val h = when (max) {
            r.toFloat() -> 60 * (((g - b) / (max - min)) % 6)
            g.toFloat() -> 60 * ((b - r) / (max - min) + 2)
            else -> 60 * ((r - g) / (max - min) + 4)
        }
        return if (h < 0) h + 360 else h
    }
}
