package dev.bryandebaun.visomega.watch

import dev.bryandebaun.visomega.Briefings
import dev.bryandebaun.visomega.RunLog
import dev.bryandebaun.visomega.v1.PlannedStep
import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.WatchPlan
import dev.bryandebaun.visomega.v1.WatchRun
import dev.bryandebaun.visomega.v1.watchRun

/**
 * A plan being followed. The place in it is worked out from the clock, so nothing is lost while the
 * watch sleeps or the app restarts. Times are in milliseconds since 1970. Plain functions, so they can
 * be tested.
 */
data class Run(val plan: WatchPlan, val step: Int, val beganAt: Long, val pausedAt: Long? = null) {
    val steps: List<PlannedStep> get() = plan.briefing.stepsList
    val over: Boolean get() = step >= steps.size
    val now: PlannedStep? get() = steps.getOrNull(step)
    val next: PlannedStep? get() = steps.getOrNull(step + 1)

    /** Before the first block: time to stretch and to set things up. */
    val gettingReady: Boolean get() = step == READY

    /** How long this block takes. */
    val length: Long get() = if (gettingReady) READY_MS else (now?.seconds ?: 0) * 1000L

    /** What is left of this block. */
    fun left(at: Long): Long = if (over) 0 else length - ((pausedAt ?: at) - beganAt)

    /** The same run at a later time, in whichever block that is. */
    fun at(time: Long): Run {
        var run = this
        while (run.pausedAt == null && !run.over && run.left(time) <= 0) {
            run = run.copy(step = run.step + 1, beganAt = run.beganAt + run.length)
        }
        return run
    }

    fun paused(time: Long): Run = at(time).let { if (it.over || it.pausedAt != null) it else it.copy(pausedAt = time) }

    fun resumed(time: Long): Run = pausedAt?.let { copy(beganAt = beganAt + (time - it), pausedAt = null) } ?: this

    /**
     * Starts the next block now, instead of when this one ends. Getting ready first jumps to its last
     * seconds, so that there is still a countdown to start everything else by.
     */
    fun skipped(time: Long): Run = at(time).let {
        when {
            it.over -> it
            it.gettingReady && it.left(time) > GO_MS -> it.copy(beganAt = time - READY_MS + GO_MS, pausedAt = it.pausedAt?.let { time })
            else -> it.copy(step = it.step + 1, beganAt = time, pausedAt = it.pausedAt?.let { time })
        }
    }

    /** How many seconds are left at the next buzz of the countdown, or null when no more are to come. */
    fun nextCount(at: Long): Int? {
        // A short block, such as half a minute of rest, would otherwise be mostly buzzing.
        val from = if (length > 2 * COUNT_FROM * 1000L) COUNT_FROM else COUNT_HARD
        return minOf(from.toLong(), left(at) / 1000).toInt().takeIf { it > 0 }
    }

    /** "Work 2 of 5" for one of several pieces that are the same, otherwise just "Warm-up". */
    fun title(): String {
        if (gettingReady) return "Get ready"
        val name = RunLog.name(now?.kind ?: return "Done")
        var first = 0
        for (part in Briefings.parts(steps)) {
            val size = 2 * part.times - 1
            if (step < first + size) {
                val piece = (step - first) / 2 + 1
                return if (part.times > 1 && now?.kind != StepKind.STEP_KIND_REST) "$name $piece of ${part.times}" else name
            }
            first += size
        }
        return name
    }

    fun toProto(): WatchRun = watchRun {
        plan = this@Run.plan
        step = this@Run.step
        beganMs = beganAt
        pausedMs = pausedAt ?: 0
    }

    companion object {
        /** The place before the first block. */
        const val READY = -1
        const val READY_MS = 5 * 60_000L

        /** What skipping leaves of getting ready: the countdown, and a moment to look up. */
        const val GO_MS = 11_000L

        /** The seconds that are buzzed at the end of a block, and how many of them are harder. */
        const val COUNT_FROM = 10
        const val COUNT_HARD = 3

        fun start(plan: WatchPlan, time: Long) = Run(plan, READY, time)

        fun of(saved: WatchRun) = Run(saved.plan, saved.step, saved.beganMs, saved.pausedMs.takeIf { it > 0 })

        /** What to do in a block, one short line each: "5.2 mph", "effort 3–4", "20 strokes/min". */
        fun goals(step: PlannedStep, log: RunLog): List<String> = listOfNotNull(
            log.goal(step.seconds, step.meters),
            when {
                step.effortTo == 0 -> null
                step.effortFrom == step.effortTo -> "effort ${step.effortTo}"
                else -> "effort ${step.effortFrom}–${step.effortTo}"
            },
            if (step.strokeRate > 0) "≤\u00A0${step.strokeRate}\u00A0strokes/min" else null,
        )

        /** "8:59". Counts a started second as a whole one, so it reaches 0:00 when the block ends. */
        fun clock(ms: Long): String = RunLog.clock(((ms + 999) / 1000).coerceAtLeast(0).toDouble())

        /** "9 min left", for a dimmed screen that is only redrawn once a minute. */
        fun roughly(ms: Long): String = if (ms < 60_000) "under 1 min left" else "${(ms + 30_000) / 60_000} min left"
    }
}
