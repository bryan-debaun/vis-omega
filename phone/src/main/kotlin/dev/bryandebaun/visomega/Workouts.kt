package dev.bryandebaun.visomega

import androidx.health.connect.client.records.ExerciseSessionRecord
import dev.bryandebaun.visomega.v1.Workout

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
fun RunLog.Companion.of(workout: Workout, miles: Boolean): RunLog? = when (workout.exerciseType) {
    in ON_FOOT -> RunLog(miles)
    in ERG -> RunLog(miles, erg = true)
    else -> null
}

/** Whole minutes from start to end, rounded down as the hub does. */
fun RunLog.Companion.minutes(workout: Workout): Long = (workout.endedAt.seconds - workout.startedAt.seconds) / 60
