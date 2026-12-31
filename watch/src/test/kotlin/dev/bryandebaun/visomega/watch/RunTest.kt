package dev.bryandebaun.visomega.watch

import dev.bryandebaun.visomega.RunLog
import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.WatchRun
import dev.bryandebaun.visomega.v1.briefing
import dev.bryandebaun.visomega.v1.plannedStep
import dev.bryandebaun.visomega.v1.watchPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunTest {
    private fun block(kind: StepKind, minutes: Int) = plannedStep {
        this.kind = kind
        seconds = minutes * 60
    }

    // 5 min warm-up, 2 × 9 min with 1 min rest, 5 min cool-down.
    private val plan = watchPlan {
        briefing = briefing {
            steps += block(StepKind.STEP_KIND_WARM_UP, 5)
            steps += block(StepKind.STEP_KIND_WORK, 9)
            steps += block(StepKind.STEP_KIND_REST, 1)
            steps += block(StepKind.STEP_KIND_WORK, 9)
            steps += block(StepKind.STEP_KIND_COOL_DOWN, 5)
        }
    }
    private val began = 1_800_000_000_000L
    private val run = Run(plan, 0, began)
    private fun min(minutes: Double) = began + (minutes * 60_000).toLong()

    @Test
    fun `moves on by the clock, even over several blocks at once`() {
        assertEquals(0, run.at(min(4.99)).step)
        assertEquals(1, run.at(min(5.0)).step)
        val later = run.at(min(15.5))
        assertEquals(3, later.step)
        assertEquals("Work 2 of 2", later.title())
        assertEquals(510_000, later.left(min(15.5)))
        assertFalse(run.at(min(28.9)).over)
        assertTrue(run.at(min(29.0)).over)
        assertEquals("Done", run.at(min(99.0)).title())
    }

    @Test
    fun `a pause stops the clock`() {
        val paused = run.paused(min(6.0))
        assertEquals(1, paused.step)
        assertEquals(paused, paused.at(min(60.0)))
        assertEquals(480_000, paused.left(min(60.0)))
        val on = paused.resumed(min(60.0))
        assertEquals(480_000, on.left(min(60.0)))
        assertEquals(2, on.at(min(68.0)).step)
        assertEquals(on, on.resumed(min(61.0)))
    }

    @Test
    fun `skipping starts the next block now`() {
        val rest = run.skipped(min(1.0)).skipped(min(2.0))
        assertEquals("Rest", rest.title())
        assertEquals(60_000, rest.left(min(2.0)))
        assertTrue(run.at(min(28.0)).skipped(min(28.0)).over)
    }

    @Test
    fun `there is time to stretch before the plan begins`() {
        val ready = Run.start(plan, began)
        assertEquals("Get ready", ready.title())
        assertEquals(300_000, ready.left(began))
        assertEquals("Warm-up", ready.at(min(5.0)).title())
        assertEquals(300_000, ready.at(min(5.0)).left(min(5.0)))
        // A pause gives all the time there is.
        assertEquals("Get ready", ready.paused(min(1.0)).at(min(60.0)).title())
    }

    @Test
    fun `skipping the time to get ready leaves the countdown`() {
        val go = Run.start(plan, began).skipped(min(1.0))
        assertEquals("Get ready", go.title())
        assertEquals(11_000, go.left(min(1.0)))
        assertEquals(10, go.nextCount(min(1.0)))
        // Again means now.
        val now = go.skipped(min(1.0) + 2000)
        assertEquals("Warm-up", now.title())
        assertEquals(300_000, now.left(min(1.0) + 2000))
    }

    @Test
    fun `the last ten seconds are counted, or three of a short block`() {
        assertEquals(10, run.nextCount(min(1.0)))
        assertEquals(10, run.nextCount(min(5.0) - 10_000))
        assertEquals(7, run.nextCount(min(5.0) - 7_400))
        assertEquals(null, run.nextCount(min(5.0) - 900))
        val short = Run(watchPlan { briefing = briefing { steps += plannedStep { seconds = 20 } } }, 0, began)
        assertEquals(3, short.nextCount(began))
    }

    @Test
    fun `a restart finds the same place`() {
        for (r in listOf(run, Run.start(plan, began), run.paused(min(6.0)))) {
            assertEquals(r, Run.of(WatchRun.parseFrom(r.toProto().toByteArray())))
        }
    }

    @Test
    fun `goals are short enough for a watch`() {
        val piece = plannedStep {
            kind = StepKind.STEP_KIND_WORK
            seconds = 600
            meters = 2000.0
            effortFrom = 3
            effortTo = 4
            strokeRate = 20
        }
        assertEquals(listOf("2:30 /500 m", "effort 3–4", "≤\u00A020\u00A0strokes/min"), Run.goals(piece, RunLog(miles = true, erg = true)))
        assertEquals("7.46 mph", Run.goals(piece, RunLog(miles = true)).first())
        assertEquals(emptyList<String>(), Run.goals(block(StepKind.STEP_KIND_REST, 1), RunLog(miles = true)))
    }

    @Test
    fun `the time left never shows a second too few`() {
        assertEquals("9:00", Run.clock(540_000))
        assertEquals("9:00", Run.clock(539_001))
        assertEquals("0:01", Run.clock(1))
        assertEquals("0:00", Run.clock(-5))
        assertEquals("9 min left", Run.roughly(520_000))
        assertEquals("under 1 min left", Run.roughly(59_000))
    }
}
