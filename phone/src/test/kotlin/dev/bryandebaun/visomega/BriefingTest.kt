package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.PlannedStep
import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.plannedStep
import dev.bryandebaun.visomega.v1.workoutStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BriefingTest {
    private val miles = RunLog(miles = true)
    private val erg = RunLog(miles = true, erg = true)

    private fun planned(minutes: Int, meters: Double, from: Int, to: Int, rate: Int = 0): PlannedStep = plannedStep {
        kind = StepKind.STEP_KIND_WORK
        seconds = minutes * 60
        this.meters = meters
        effortFrom = from
        effortTo = to
        strokeRate = rate
    }

    private fun done(minutes: Int, meters: Double, effort: Int) = workoutStep {
        kind = StepKind.STEP_KIND_WORK
        seconds = minutes * 60
        this.meters = meters
        this.effort = effort
    }

    @Test
    fun `says what each block is`() {
        assertEquals(
            "6 mph (10:00 /mi) · effort 3 to 4",
            Briefings.line(planned(30, 3 * 1609.344, 3, 4), miles),
        )
        assertEquals(
            "2000 m (2:30 /500 m) · effort 4 · up to 18 strokes a minute",
            Briefings.line(planned(10, 2000.0, 4, 4, 18), erg),
        )
        assertEquals("", Briefings.line(planned(20, 0.0, 0, 0), miles))
    }

    @Test
    fun `puts the same pieces together, and nothing else`() {
        val piece = planned(9, 1800.0, 3, 4, 20)
        val rest = plannedStep {
            kind = StepKind.STEP_KIND_REST
            seconds = 60
        }
        val longRest = plannedStep {
            kind = StepKind.STEP_KIND_REST
            seconds = 120
        }
        val warmUp = plannedStep {
            kind = StepKind.STEP_KIND_WARM_UP
            seconds = 300
        }
        fun headings(vararg steps: PlannedStep) = Briefings.parts(steps.toList()).map(Briefings::heading)
        assertEquals(
            listOf("Warm-up · 5 min", "3 × 9 min / 1 min rest", "Warm-up · 5 min"),
            headings(warmUp, piece, rest, piece, rest, piece, warmUp),
        )
        assertEquals(
            listOf("2 × 9 min / 1 min rest", "Rest · 2 min", "Work · 9 min"),
            headings(piece, rest, piece, longRest, piece),
        )
        assertEquals(
            listOf("Work · 9 min", "Rest · 1 min", "Work · 8 min"),
            headings(piece, rest, planned(8, 1600.0, 3, 4, 20)),
        )
        assertEquals(listOf("Work · 9 min", "Rest · 1 min"), headings(piece, rest))
        assertEquals(emptyList<String>(), headings())
    }

    @Test
    fun `gives each piece its own split, and the average`() {
        val rest = plannedStep {
            kind = StepKind.STEP_KIND_REST
            seconds = 60
        }
        // 500 m in these seconds, for 9 minutes.
        val pieces = listOf(156, 156, 153, 151).map { planned(9, 500.0 * 540 / it, 3, 4, 20) }
        val part = Briefings.parts(pieces.flatMap { listOf(it, rest) }.dropLast(1)).single()
        assertEquals("4 × 9 min / 1 min rest", Briefings.heading(part))
        assertEquals(
            "2:34 /500 m on average: 2:36, 2:36, 2:33, 2:31 · effort 3 to 4 · up to 20 strokes a minute",
            Briefings.line(part, erg),
        )
        val same = Briefings.parts(listOf(pieces[0], rest, pieces[0])).single()
        assertNull(Briefings.each(same, erg))
        assertEquals(Briefings.line(pieces[0], erg), Briefings.line(same, erg))
    }

    @Test
    fun `adds the plan up, without a distance when part of it goes by feel`() {
        val known = planned(30, 1609.344, 3, 4)
        assertEquals("60 min · 2 mi · effort up to 6", Briefings.total(listOf(known, planned(30, 1609.344, 5, 6)), miles))
        assertEquals("60 min · effort up to 4", Briefings.total(listOf(known, planned(30, 0.0, 1, 2)), miles))
    }

    @Test
    fun `compares what was done with the plan`() {
        val plan = listOf(planned(30, 1609.344 * 3, 3, 4))
        fun with(vararg blocks: dev.bryandebaun.visomega.v1.WorkoutStep) = Briefings.compared(plan, blocks.toList(), miles)
        assertEquals("Against the plan: as long, as far, as hard as planned.", with(done(30, 1609.344 * 3, 4)))
        assertEquals(
            "Against the plan: 5 min longer, 0.5 mi farther, harder than planned.",
            with(done(35, 1609.344 * 3.5, 7)),
        )
        assertEquals(
            "Against the plan: 10 min shorter, 1 mi less far, easier than planned.",
            with(done(20, 1609.344 * 2, 2)),
        )
        assertEquals("Against the plan: as long, as far.", with(done(30, 1609.344 * 3, 0)))
        assertNull(with())
        assertNull(Briefings.compared(emptyList(), listOf(done(30, 1.0, 1)), miles))
    }
}
