package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.Briefing
import dev.bryandebaun.visomega.v1.Evidence
import dev.bryandebaun.visomega.v1.PlannedStep
import dev.bryandebaun.visomega.v1.Sport
import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.Tip
import dev.bryandebaun.visomega.v1.WorkoutStep
import kotlin.math.abs

/** The words on a plan, before and after a workout. Plain functions, so they can be tested. */
object Briefings {
    val SPORTS = listOf(
        Sport.SPORT_RUN to "Run",
        Sport.SPORT_ERG to "Erg",
        Sport.SPORT_RIDE to "Ride",
        Sport.SPORT_SOCCER to "Soccer",
    )
    val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    fun name(sport: Sport): String = SPORTS.firstOrNull { it.first == sport }?.second ?: "Nothing"

    /** The lengths to pick from. Soccer lasts as long as it lasts. */
    fun lengths(sport: Sport): List<Int> = when (sport) {
        Sport.SPORT_RIDE -> listOf(60, 90, 120, 180)
        Sport.SPORT_SOCCER -> emptyList()
        else -> listOf(30, 45, 60)
    }

    fun log(briefing: Briefing, miles: Boolean) = RunLog(miles, erg = briefing.sport == Sport.SPORT_ERG)

    /** "43 min · 3.4 mi · effort up to 4". The distance is left out when any block goes by feel. */
    fun total(steps: List<PlannedStep>, log: RunLog): String = listOfNotNull(
        "${RunLog.trimmed(steps.sumOf { it.seconds } / 60.0)} min",
        if (measured(steps)) log.distance(steps.sumOf { it.meters }) else null,
        steps.maxOf { it.effortTo }.takeIf { it > 0 }?.let { "effort up to $it" },
    ).joinToString(" · ")

    /** A block, or the same one several times with a rest in between. */
    data class Part(val step: PlannedStep, val times: Int = 1, val rest: PlannedStep? = null)

    /** Puts pieces that are all the same together, the way rowers write them: 5 × 9 min / 1 min rest. */
    fun parts(steps: List<PlannedStep>): List<Part> {
        val found = mutableListOf<Part>()
        var i = 0
        while (i < steps.size) {
            val step = steps[i]
            val rest = steps.getOrNull(i + 1)?.takeIf { it.kind == StepKind.STEP_KIND_REST }
            var times = 1
            while (rest != null && steps.getOrNull(i + 2 * times - 1) == rest && steps.getOrNull(i + 2 * times) == step) {
                times++
            }
            found += if (times > 1) Part(step, times, rest) else Part(step)
            i += 2 * times - 1
        }
        return found
    }

    /** "Warm-up · 5 min", or "5 × 9 min / 1 min rest". */
    fun heading(part: Part): String {
        fun minutes(step: PlannedStep) = "${RunLog.trimmed(step.seconds / 60.0)} min"
        val rest = part.rest ?: return "${RunLog.name(part.step.kind)} · ${minutes(part.step)}"
        return "${part.times} × ${minutes(part.step)} / ${minutes(rest)} rest"
    }

    /** "5.2 mph (11:32 /mi) · effort 3 to 4", and the stroke rate on the erg. Empty for a rest. */
    fun line(step: PlannedStep, log: RunLog): String = listOfNotNull(
        if (step.meters > 0) log.rate(step.seconds, step.meters) else null,
        when {
            step.effortTo == 0 -> null
            step.effortFrom == step.effortTo -> "effort ${step.effortTo}"
            else -> "effort ${step.effortFrom} to ${step.effortTo}"
        },
        if (step.strokeRate > 0) "up to ${step.strokeRate} strokes a minute" else null,
    ).joinToString(" · ")

    /** Whether every block says how far. A rest is for standing still, so there none is right. */
    fun measured(steps: List<PlannedStep>): Boolean =
        steps.all { it.meters > 0 || it.kind == StepKind.STEP_KIND_REST }

    fun evidence(tip: Tip): String = when (tip.evidence) {
        Evidence.EVIDENCE_STRONG -> "Well supported"
        Evidence.EVIDENCE_SOME -> "Some support"
        Evidence.EVIDENCE_THIN -> "Worth trying, hardly tested"
        else -> "From your log"
    }

    /** "Against the plan: 2 min longer, 0.1 mi farther, harder than planned." Null without both. */
    fun compared(planned: List<PlannedStep>, done: List<WorkoutStep>, log: RunLog): String? {
        if (planned.isEmpty() || done.isEmpty()) return null
        val minutes = (done.sumOf { it.seconds } - planned.sumOf { it.seconds }) / 60.0
        val length = when {
            abs(minutes) < 1 -> "as long"
            minutes > 0 -> "${RunLog.trimmed(minutes)} min longer"
            else -> "${RunLog.trimmed(-minutes)} min shorter"
        }
        val meters = done.sumOf { it.meters } - planned.sumOf { it.meters }
        val distance = when {
            !measured(planned) -> null
            abs(meters) < SAME_METERS -> "as far"
            meters > 0 -> "${log.distance(meters)} farther"
            else -> "${log.distance(-meters)} less far"
        }
        return "Against the plan: ${listOfNotNull(length, distance, felt(planned, done)).joinToString(", ")}."
    }

    /** By the hardest block, because that is what a plan is meant to keep in hand. */
    private fun felt(planned: List<PlannedStep>, done: List<WorkoutStep>): String? {
        val hardest = done.filter { it.kind == StepKind.STEP_KIND_WORK }.maxOfOrNull { it.effort } ?: 0
        val goal = planned.maxBy { it.effortTo }
        return when {
            hardest == 0 || goal.effortTo == 0 -> null
            hardest > goal.effortTo -> "harder than planned"
            hardest < goal.effortFrom -> "easier than planned"
            else -> "as hard as planned"
        }
    }

    private const val SAME_METERS = 50.0
}
