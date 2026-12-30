package dev.bryandebaun.visomega

import androidx.health.connect.client.records.ExerciseSessionRecord
import dev.bryandebaun.visomega.v1.PlannedStep
import dev.bryandebaun.visomega.v1.SplitEvery
import dev.bryandebaun.visomega.v1.StepKind
import dev.bryandebaun.visomega.v1.Stretch
import dev.bryandebaun.visomega.v1.Workout
import dev.bryandebaun.visomega.v1.WorkoutStep
import dev.bryandebaun.visomega.v1.splitEvery
import dev.bryandebaun.visomega.v1.workoutStep
import java.util.Locale
import kotlin.math.abs

/** One block of a run or erg piece while it is being typed. */
data class StepRow(
    val kind: StepKind,
    val minutes: String = "",
    /** The speed on the treadmill, or the split on the erg. */
    val speed: String = "",
    val effort: String = "",
)

/**
 * The numbers and words for what was done in a run or on the erg. The hub keeps seconds and meters;
 * people type minutes, and what the machine shows: a treadmill's speed or an erg's split. Plain
 * functions, so they can be tested.
 */
class RunLog(miles: Boolean, val erg: Boolean = false) {
    private val meters = if (erg) 1.0 else if (miles) TrackerText.KM_PER_MILE * 1000 else 1000.0
    val distanceUnit = if (erg) "m" else if (miles) "mi" else "km"
    val speedUnit = if (erg) "Split" else if (miles) "mph" else "km/h"

    /** A pace is the time for this far: a mile, a kilometer, or 500 m on the erg. */
    private val paceMeters = if (erg) 500.0 else meters
    private val paceUnit = if (erg) "/500 m" else "/$distanceUnit"

    /** How far to split until something else is typed. */
    val usualSplit = if (erg) "500" else "1"

    fun rows(steps: List<WorkoutStep>): List<StepRow> = steps.map {
        StepRow(
            it.kind,
            trimmed(it.seconds / 60.0),
            typed(it.seconds, it.meters),
            if (it.effort > 0) it.effort.toString() else "",
        )
    }

    /** The planned blocks to start from, or none if the plan went by feel alone. */
    fun planned(steps: List<PlannedStep>): List<StepRow> =
        if (steps.isEmpty() || !Briefings.measured(steps)) {
            emptyList()
        } else {
            steps.map { StepRow(it.kind, trimmed(it.seconds / 60.0), typed(it.seconds, it.meters)) }
        }

    /** What to send the hub, or null while something is missing or can't be right. */
    fun steps(rows: List<StepRow>): List<WorkoutStep>? = rows.map { step(it) ?: return null }

    private fun step(row: StepRow): WorkoutStep? {
        val minutes = row.minutes.toDoubleOrNull()?.takeIf { it > 0 && it <= MAX_MINUTES } ?: return null
        val length = Math.round(minutes * 60).toInt().takeIf { it > 0 } ?: return null
        val covered = covered(row.speed, length) ?: return null
        val felt = if (row.effort.isBlank()) 0 else row.effort.toIntOrNull()?.takeIf { it in 1..10 } ?: return null
        return workoutStep {
            kind = row.kind
            seconds = length
            meters = covered
            effort = felt
        }
    }

    /** How far [typed] goes in so many seconds. 0 is standing still. */
    private fun covered(typed: String, seconds: Int): Double? = when {
        erg && typed != "0" -> Split.read(typed)?.let { seconds / it * paceMeters }
        else -> typed.toDoubleOrNull()?.takeIf { it in 0.0..MAX_SPEED }?.let { it * meters * seconds / 3600 }
    }

    /** What to type for so many meters in so many seconds. */
    private fun typed(seconds: Int, distance: Double): String = when {
        !erg -> trimmed(speed(seconds, distance))
        distance > 0 -> Split.show(seconds / distance * paceMeters)
        else -> "0"
    }

    /** "3.1 mi in 30 min". */
    fun total(steps: List<WorkoutStep>): String =
        "${distance(steps.sumOf { it.meters })} in ${trimmed(steps.sumOf { it.seconds } / 60.0)} min"

    /** "12 min · 5 mph (12:00 /mi) · effort 4 · 140 bpm". */
    fun line(step: WorkoutStep, result: Stretch?): String = listOfNotNull(
        "${trimmed(step.seconds / 60.0)} min",
        rate(step.seconds, step.meters),
        if (step.effort > 0) "effort ${step.effort}" else null,
        result?.let(::heartRate),
    ).joinToString(" · ")

    /** "5 mph (12:00 /mi)", or "2150 m (2:20 /500 m)" on the erg. */
    fun rate(seconds: Int, distance: Double): String {
        val amount = if (erg) distance(distance) else "${trimmed(speed(seconds, distance))} $speedUnit"
        return amount + (pace(seconds.toDouble(), distance)?.let { " ($it)" } ?: "")
    }

    /** "0.5 mi in 4:50 · 9:40 /mi · 151 bpm". A whole mile is its own pace, so it isn't said twice. */
    fun line(split: Stretch): String = listOfNotNull(
        "${distance(split.meters)} in ${clock(split.seconds)}",
        if (abs(split.meters - paceMeters) >= 1) pace(split.seconds, split.meters) else null,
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
        if (distance >= 1) "${clock(seconds / distance * paceMeters)} $paceUnit" else null

    private fun speed(seconds: Int, distance: Double): Double = distance / meters / seconds * 3600

    fun distance(of: Double): String = "${if (erg) whole(of) else trimmed(of / meters)} $distanceUnit"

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

        private val ON_FOOT = setOf(
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL,
            ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
        )
        private val ERG = setOf(
            ExerciseSessionRecord.EXERCISE_TYPE_ROWING,
            ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE,
        )

        /** How to log a workout, or null for one that has no speeds or meters to type in. */
        fun of(workout: Workout, miles: Boolean): RunLog? = when (workout.exerciseType) {
            in ON_FOOT -> RunLog(miles)
            in ERG -> RunLog(miles, erg = true)
            else -> null
        }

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
        internal fun trimmed(value: Double): String =
            "%.2f".format(Locale.US, value).trimEnd('0').trimEnd('.')

        private fun whole(value: Double): String = Math.round(value).toString()
    }
}
