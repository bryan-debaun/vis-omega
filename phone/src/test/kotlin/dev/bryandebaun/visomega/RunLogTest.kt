package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.plannedStep
import dev.bryandebaun.visomega.v1.stretch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunLogTest {
    private val miles = RunLog(miles = true)
    private val km = RunLog(miles = false)
    private val work = StepKind.STEP_KIND_WORK

    private fun row(minutes: String, speed: String, effort: String = "") = StepRow(work, minutes, speed, effort)

    @Test
    fun `turns minutes and speed into seconds and meters`() {
        val (first, second) = miles.steps(listOf(row("30", "6", "7"), row("1.5", "0")))!!
        assertEquals(1800, first.seconds)
        assertEquals(3 * 1609.344, first.meters, 1e-6)
        assertEquals(7, first.effort)
        assertEquals(90, second.seconds)
        assertEquals(0.0, second.meters, 0.0)
        assertEquals(0, second.effort)
        assertEquals(5000.0, km.steps(listOf(row("30", "10")))!!.single().meters, 1e-6)
    }

    @Test
    fun `shows a saved block just as it was typed`() {
        val typed = listOf(row("12", "5.2", "4"), row("1.67", "6.05"), StepRow(StepKind.STEP_KIND_COOL_DOWN, "5", "3"))
        assertEquals(typed, miles.rows(miles.steps(typed)!!))
        assertEquals(typed, km.rows(km.steps(typed)!!))
    }

    @Test
    fun `can't be saved while a block is missing something`() {
        val good = row("5", "3")
        for (bad in listOf(
            row("", "5"), row("5", ""), row("0", "5"), row("0.001", "5"), row("5", "-1"),
            row("5", "5", "11"), row("5", "5", "0"), row("5", "5", "2.5"), row("NaN", "5"), row("5", "NaN"),
        )) {
            assertNull("$bad", miles.steps(listOf(good, bad)))
        }
    }

    @Test
    fun `adds the blocks up`() {
        assertEquals("3.5 mi in 40 min", miles.total(miles.steps(listOf(row("30", "6"), row("10", "3")))!!))
    }

    @Test
    fun `says how each block went`() {
        val step = miles.steps(listOf(row("12", "5", "4")))!!.single()
        val read = stretch {
            heartRate = 139.6
            heartRateReadings = 100
        }
        assertEquals("12 min · 5 mph (12:00 /mi) · effort 4 · 140 bpm", miles.line(step, read))
        assertEquals("12 min · 5 mph (12:00 /mi) · effort 4", miles.line(step, stretch { }))
        assertEquals("12 min · 8.05 km/h (7:27 /km) · effort 4", km.line(step, null))
        val still = miles.steps(listOf(row("2", "0")))!!.single()
        assertEquals("2 min · 0 mph", miles.line(still, null))
    }

    @Test
    fun `says how each split went`() {
        val mile = stretch {
            seconds = 599.7
            meters = 1609.344
            heartRate = 150.0
            heartRateReadings = 1
        }
        assertEquals("1 mi in 10:00 · 150 bpm", miles.line(mile))
        val rest = stretch {
            seconds = 60.0
            meters = 402.336
        }
        assertEquals("0.25 mi in 1:00 · 4:00 /mi", miles.line(rest))
        assertEquals("0 mi in 1:00", miles.line(stretch { seconds = 60.0 }))
        assertEquals("1:02:05", RunLog.clock(3725.0))
    }

    @Test
    fun `splits by time or by distance`() {
        val byDistance = miles.splitEvery(byTime = false, "0.5")!!
        assertEquals(804.672, byDistance.meters, 1e-6)
        assertEquals("every 0.5 mi", miles.every(byDistance))
        val byTime = miles.splitEvery(byTime = true, "2.5")!!
        assertEquals(150, byTime.seconds)
        assertEquals("every 2.5 min", miles.every(byTime))
        assertTrue(miles.byTime(byTime))
        for (bad in listOf("", "0", "-1", "x", "NaN", "0.01", "9999")) {
            assertNull(bad, miles.splitEvery(byTime = true, bad))
            assertNull(bad, miles.splitEvery(byTime = false, bad))
        }
    }

    @Test
    fun `takes splits on the erg`() {
        val erg = RunLog(miles = true, erg = true)
        val steps = erg.steps(listOf(row("10", "200", "4"), row("2", "0")))!!
        assertEquals(2500.0, steps[0].meters, 1e-9)
        assertEquals("2500 m in 12 min", erg.total(steps))
        assertEquals("10 min · 2500 m (2:00 /500 m) · effort 4", erg.line(steps[0], null))
        assertEquals(listOf(row("10", "2:00", "4"), row("2", "0")), erg.rows(steps))
        assertEquals("every 500 m", erg.every(erg.splitEvery(byTime = false, erg.usualSplit)!!))
        val split = stretch {
            seconds = 121.0
            meters = 500.0
        }
        assertEquals("500 m in 2:01", erg.line(split))
    }

    @Test
    fun `starts from the plan, unless it went by feel`() {
        val walk = plannedStep {
            kind = StepKind.STEP_KIND_WARM_UP
            seconds = 300
            meters = 402.336
            effortTo = 2
        }
        assertEquals(listOf(StepRow(StepKind.STEP_KIND_WARM_UP, "5", "3")), miles.planned(listOf(walk)))
        assertEquals(emptyList<StepRow>(), miles.planned(listOf(walk, plannedStep { seconds = 60 })))
        assertEquals(emptyList<StepRow>(), miles.planned(emptyList()))
        val rest = plannedStep {
            kind = StepKind.STEP_KIND_REST
            seconds = 60
        }
        assertEquals(StepRow(StepKind.STEP_KIND_REST, "1", "0"), miles.planned(listOf(walk, rest))[1])
    }

    @Test
    fun `puts a new block before the cool-down`() {
        assertEquals(2, RunLog.nextPlace(RunLog.EMPTY))
        assertEquals(1, RunLog.nextPlace(listOf(row("5", "5"))))
        assertEquals(0, RunLog.nextPlace(emptyList()))
    }
}
