package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.Exercise
import dev.bryandebaun.visomega.v1.ExerciseGroup
import dev.bryandebaun.visomega.v1.ExerciseSource
import dev.bryandebaun.visomega.v1.Tracker
import java.time.LocalDate

/** The words and choices for the hub's list of exercises. Plain functions, so they can be tested. */
object Exercises {
    /** An older hub has no list, so it isn't offered there. */
    fun offered(tracker: Tracker): Boolean = tracker.metricsList.any { it.byExercise }

    /** The groups to choose from: the ones around [picked], and the ones in it. The widest at first. */
    fun choices(groups: List<ExerciseGroup>, picked: String): List<ExerciseGroup> =
        path(groups, picked) + groups.filter { it.parent == picked }

    /** Where tapping [tapped] leads: into it, or out of it again when it is already picked. */
    fun afterTap(groups: List<ExerciseGroup>, picked: String, tapped: ExerciseGroup): String =
        if (path(groups, picked).any { it.id == tapped.id }) tapped.parent else tapped.id

    /** From the widest group down to [id]. */
    fun path(groups: List<ExerciseGroup>, id: String): List<ExerciseGroup> =
        generateSequence(groups.find { it.id == id }) { g -> groups.find { it.id == g.parent } }.toList().asReversed()

    /** "Last: 3 × 10, 1 × 8 reps, yesterday", or null when it was never done. */
    fun last(exercise: Exercise, today: LocalDate): String? {
        if (!exercise.hasLast()) return null
        val day = Day.name(LocalDate.parse(exercise.last.date), today).let {
            if (it == "Today" || it == "Yesterday") it.lowercase() else it
        }
        return "Last: ${TrackerText.runs(exercise.last.amountsList)} ${if (exercise.held) "sec" else "reps"}, $day"
    }

    /** "Beginner · pull-up bar", leaving out what the hub doesn't know. */
    fun needs(exercise: Exercise): String =
        listOf(exercise.level, exercise.equipment).filter { it.isNotEmpty() }.joinToString(" · ").let(TrackerText::capital)

    /** Who to thank for the text, as its license asks. */
    fun credit(source: ExerciseSource): String {
        val by = if (source.author.isEmpty()) "" else ", by ${source.author}"
        val renamed = if (source.originalName.isEmpty()) "" else " It is called “${source.originalName}” there."
        return "From ${source.name}$by. ${source.license}.$renamed"
    }
}
