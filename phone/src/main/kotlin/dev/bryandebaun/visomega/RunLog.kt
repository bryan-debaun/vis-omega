package dev.bryandebaun.visomega

import androidx.health.connect.client.records.ExerciseSessionRecord
import dev.bryandebaun.visomega.v1.SplitEvery
import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.Stretch
import dev.bryandebaun.visomega.v1.Workout
import dev.bryandebaun.visomega.v1.WorkoutStep
import dev.bryandebaun.visomega.v1.splitEvery
import dev.bryandebaun.visomega.v1.workoutStep
import java.util.Locale
import kotlin.math.abs

/** One block of a run while it is being typed. */
data class StepRow(
    val kind: StepKind,
    val minutes: String = "",
    val speed: String = "",
    val effort: String = "",
)

/**
 * The numbers and words for what was done in a run. The hub keeps seconds and meters; people type
 * minutes and the speed on the treadmill. Plain functions, so they can be tested.
 */
class RunLog(miles: Boolean) {
    private val meters = if (miles) TrackerText.KM_PER_MILE * 1000 else 1000.0
    val distanceUnit = if (miles) "mi" else "km"
    val speedUnit = if (miles) "mph" else "km/h"

    fun rows(steps: List<WorkoutStep>): List<StepRow> = steps.map {
        StepRow(
            it.kind,
            trimmed(it.seconds / 60.0),
            trimmed(speed(it)),
            if (it.effort > 0) it.effort.toString() else "",
        )
    }

    /** What to send the hub, or null while something is missing or can't be right. */
    fun steps(rows: List<StepRow>): List<WorkoutStep>? = rows.map { step(it) ?: return null }

    private fun step(row: StepRow): WorkoutStep? {
        val minutes = row.minutes.toDoubleOrNull()?.takeIf { it > 0 && it <= MAX_MINUTES } ?: return null
        val length = Math.round(minutes * 60).toInt().takeIf { it > 0 } ?: return null
        val speed = row.speed.toDoubleOrNull()?.takeIf { it in 0.0..MAX_SPEED } ?: return null
        val felt = if (row.effort.isBlank()) 0 else row.effort.toIntOrNull()?.takeIf { it in 1..10 } ?: return null
        return workoutStep {
            kind = row.kind
            seconds = length
            meters = speed * this@RunLog.meters * length / 3600
            effort = felt
        }
    }

    /** "3.1 mi in 30 min". */
    fun total(steps: List<WorkoutStep>): String =
        "${distance(steps.sumOf { it.meters })} in ${trimmed(steps.sumOf { it.seconds } / 60.0)} min"

    /** "12 min · 5 mph (12:00 /mi) · effort 4 · 140 bpm". */
    fun line(step: WorkoutStep, result: Stretch?): String = listOfNotNull(
        "${trimmed(step.seconds / 60.0)} min",
        "${trimmed(speed(step))} $speedUnit" +
            (pace(step.seconds.toDouble(), step.meters)?.let { " ($it)" } ?: ""),
        if (step.effort > 0) "effort ${step.effort}" else null,
        result?.let(::heartRate),
    ).joinToString(" · ")

    /** "0.5 mi in 4:50 · 9:40 /mi · 151 bpm". A whole mile is its own pace, so it isn't said twice. */
    fun line(split: Stretch): String = listOfNotNull(
        "${distance(split.meters)} in ${clock(split.seconds)}",
        if (abs(split.meters - meters) >= 1) pace(split.seconds, split.meters) else null,
        heartRate(split),
    ).joinToString(" · ")

    /** Nothing when the watch wasn't reading it, rather than a zero. */
    private fun heartRate(part: Stretch): String? =
        if (part.heartRateReadings > 0) "${Math.round(part.heartRate)} bpm" else null

    fun byTime(every: SplitEvery): Boolean = every.everyCase == SplitEvery.EveryCase.SECONDS

    /** The number to show for how often to split, in minutes or in the distance unit. */
    fun typed(every: SplitEvery): String = trimmed(if (byTime(every)) every.seconds / 60.0 else every.meters / meters)

    /** "every 1 mi" or "every 5 min". */
    fun every(every: SplitEvery): String = "every ${typed(every)} ${if (byTime(every)) "min" else distanceUnit}"

    /** How often to split, or null while [typed] can't be. */
    fun splitEvery(byTime: Boolean, typed: String): SplitEvery? {
        val amount = typed.toDoubleOrNull() ?: return null
        return splitEvery {
            if (byTime) {
                seconds = Math.round(amount * 60).toInt().takeIf { it >= 30 && amount <= MAX_MINUTES } ?: return null
            } else {
                meters = (amount * this@RunLog.meters).takeIf { it in 100.0..MAX_SPLIT_METERS } ?: return null
            }
        }
    }

    /** "12:00 /mi". Standing still has none. */
    private fun pace(seconds: Double, distance: Double): String? =
        if (distance >= 1) "${clock(seconds / distance * meters)} /$distanceUnit" else null

    private fun speed(step: WorkoutStep): Double = step.meters / meters / step.seconds * 3600

    private fun distance(of: Double): String = "${trimmed(of / meters)} $distanceUnit"

    companion object {
        /** The tracker workouts are logged under. */
        const val TRACKER = "workout"
        private const val MAX_MINUTES = 1440.0
        private const val MAX_SPEED = 60.0
        private const val MAX_SPLIT_METERS = 500_000.0

        val KINDS = listOf(
            StepKind.STEP_KIND_WARM_UP to "Warm-up",
            StepKind.STEP_KIND_WORK to "Work",
            StepKind.STEP_KIND_REST to "Rest",
            StepKind.STEP_KIND_COOL_DOWN to "Cool-down",
        )

        /** What to fill in when nothing was logged yet. */
        val EMPTY = listOf(
            StepRow(StepKind.STEP_KIND_WARM_UP),
            StepRow(StepKind.STEP_KIND_WORK),
            StepRow(StepKind.STEP_KIND_COOL_DOWN),
        )

        fun name(kind: StepKind): String = KINDS.firstOrNull { it.first == kind }?.second ?: "Work"

        /** Runs and walks: the ones a treadmill can do, and where the watch counts steps. */
        fun onFoot(workout: Workout): Boolean = workout.exerciseType in setOf(
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL,
            ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
        )

        /** Whole minutes from start to end, rounded down as the hub does. */
        fun minutes(workout: Workout): Long = (workout.endedAt.seconds - workout.startedAt.seconds) / 60

        /** Where a new block goes: at the end, but before the cool-down. */
        fun nextPlace(rows: List<StepRow>): Int =
            if (rows.lastOrNull()?.kind == StepKind.STEP_KIND_COOL_DOWN) rows.size - 1 else rows.size

        /** "9:40", or "1:02:05" from an hour on. */
        fun clock(seconds: Double): String {
            val whole = Math.round(seconds)
            val (hours, minutes, rest) = Triple(whole / 3600, whole / 60 % 60, whole % 60)
            return if (hours > 0) {
                "%d:%02d:%02d".format(Locale.US, hours, minutes, rest)
            } else {
                "%d:%02d".format(Locale.US, minutes, rest)
            }
        }

        /** Two decimals at most, and none that say nothing: "5.2", "12". */
        private fun trimmed(value: Double): String =
            "%.2f".format(Locale.US, value).trimEnd('0').trimEnd('.')
    }
}
