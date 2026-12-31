package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.exercise
import dev.bryandebaun.visomega.v1.exerciseGroup
import dev.bryandebaun.visomega.v1.exerciseSource
import dev.bryandebaun.visomega.v1.lastSets
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExercisesTest {
    private val groups = listOf("core" to "", "abdominals" to "core", "obliques" to "abdominals", "legs" to "").map { (id, within) ->
        exerciseGroup { this.id = id; name = TrackerText.capital(id); parent = within }
    }

    private fun choices(picked: String) = Exercises.choices(groups, picked).map { it.id }

    @Test
    fun `groups open one step at a time, and close again`() {
        assertEquals(listOf("core", "legs"), choices(""))
        assertEquals(listOf("core", "abdominals"), choices("core"))
        assertEquals(listOf("core", "abdominals", "obliques"), choices("abdominals"))
        fun tap(picked: String, id: String) = Exercises.afterTap(groups, picked, groups.first { it.id == id })
        assertEquals("abdominals", tap("core", "abdominals"))
        assertEquals("core", tap("obliques", "abdominals"))
        assertEquals("", tap("obliques", "core"))
    }

    @Test
    fun `the last time says how much and when`() {
        val today = LocalDate.of(2026, 12, 30)
        fun last(date: String, isHeld: Boolean, vararg amounts: Double) = Exercises.last(
            exercise { held = isHeld; last = lastSets { this.date = date; this.amounts += amounts.toList() } },
            today,
        )
        assertEquals("Last: 3 × 10, 1 × 8 reps, yesterday", last("2026-12-29", false, 10.0, 10.0, 10.0, 8.0))
        assertEquals("Last: 1 × 30 sec, Mon, Dec 21", last("2026-12-21", true, 30.0))
        assertNull(Exercises.last(exercise {}, today))
    }

    @Test
    fun `the credit names the author, the license and the old name`() {
        assertEquals(
            "From wger, by Ann. CC-BY-SA 4. It is called “Hollow” there.",
            Exercises.credit(exerciseSource { name = "wger"; author = "Ann"; license = "CC-BY-SA 4"; originalName = "Hollow" }),
        )
        assertEquals("From free-exercise-db. Public domain.", Exercises.credit(exerciseSource { name = "free-exercise-db"; license = "Public domain" }))
    }
}
