package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.entry
import dev.bryandebaun.visomega.v1.metric
import dev.bryandebaun.visomega.v1.tracker
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackerTextTest {
    private val miles = TrackerText(miles = true)
    private val km = TrackerText(miles = false)
    private val distance = metric { id = "distance"; unit = "km" }

    private fun label(id: String, unit: String) = miles.label(metric { this.id = id; this.unit = unit })

    @Test
    fun `distance is typed and shown in the chosen unit, and kept in kilometers`() {
        assertEquals("Distance (mi)", miles.label(distance))
        assertEquals("Distance (km)", km.label(distance))
        assertEquals(5.0, km.stored(distance, 5.0), 0.0)
        assertEquals(8.04672, miles.stored(distance, 5.0), 1e-9)
        assertEquals("5 mi", miles.amount(distance, miles.stored(distance, 5.0)))
        assertEquals("3.1 mi", miles.amount(distance, 5.0))
        assertEquals("5 km", km.amount(distance, 5.0))
        val weight = metric { id = "weight"; unit = "lb" }
        assertEquals("150.5 lb", miles.amount(weight, miles.stored(weight, 150.5)))
    }

    @Test
    fun `a target is shown with the amount so far`() {
        val protein = metric { id = "protein"; unit = "g"; target = 100.0 }
        assertEquals("62.5 of 100 g", miles.today(protein, 62.5))
        assertEquals("0 of 100 g", miles.today(protein, null))
        assertEquals("5 km", km.today(distance, 5.0))
        assertEquals(null, km.today(distance, null))
    }

    @Test
    fun `every set is its own amount`() {
        assertEquals(listOf(10.0, 10.0, 10.0), TrackerText.eachSet("3", "10"))
        assertEquals(listOf(25.0), TrackerText.eachSet("", "25"))
        assertEquals(emptyList<Double>(), TrackerText.eachSet("", ""))
        for ((sets, reps) in listOf("3" to "", "0" to "10", "21" to "10", "3" to "0")) {
            assertEquals(null, TrackerText.eachSet(sets, reps))
        }
    }

    @Test
    fun `sets are listed in the order they were done`() {
        val strength = tracker {
            id = "strength"
            metrics += metric { id = "pullups"; unit = "pull-ups"; sets = true }
            metrics += metric { id = "dips"; unit = "dips"; sets = true }
        }
        val newestFirst = listOf(8.0, 10.0, 10.0, 10.0).map {
            entry { trackerId = "strength"; metricId = "pullups"; value = it }
        }
        assertEquals(listOf("Pull-ups: 3 × 10, 1 × 8"), miles.sets(strength, newestFirst))
    }

    @Test
    fun `exercises from the list are named, each on its own line`() {
        val strength = tracker {
            id = "strength"
            metrics += metric { id = "pushups"; unit = "push-ups"; sets = true }
            metrics += metric { id = "reps"; unit = "reps"; sets = true; byExercise = true }
            metrics += metric { id = "hold"; unit = "sec"; sets = true; byExercise = true }
        }
        fun set(metric: String, amount: Double, name: String = "") = entry {
            trackerId = "strength"; metricId = metric; value = amount; exerciseName = name
        }
        val newestFirst = listOf(
            set("hold", 30.0, "Plank"),
            set("reps", 12.0, "Crunch"),
            set("reps", 5.0, "V-Up"),
            set("reps", 12.0, "Crunch"),
            set("pushups", 10.0, "Push-Up"),
            set("pushups", 10.0),
        )
        assertEquals(
            listOf("Push-ups: 2 × 10", "Crunch: 2 × 12", "V-Up: 1 × 5", "Plank: 1 × 30 sec"),
            miles.sets(strength, newestFirst),
        )
    }

    @Test
    fun `a label does not repeat itself`() {
        assertEquals("Pull-ups", label("pullups", "pull-ups"))
        assertEquals("Volume (oz)", label("volume", "oz"))
    }

    @Test
    fun `workouts are added up by kind`() {
        val workout = tracker {
            id = "workout"
            metrics += metric { id = "minutes"; unit = "min" }
            metrics += metric { id = "distance"; unit = "km" }
        }
        fun logged(kind: String, metric: String, amount: Double, on: String = "workout") = entry {
            trackerId = on
            metricId = metric
            value = amount
            activity = kind
        }
        val entries = listOf(
            logged("running", "distance", 5.0),
            logged("running", "minutes", 20.0),
            logged("running", "minutes", 10.0),
            logged("soccer", "minutes", 60.0),
            logged("", "minutes", 15.0),
            logged("running", "minutes", 99.0, on = "music"),
        )
        assertEquals(
            listOf("Running: 30 min · 5 km", "Soccer: 60 min"),
            km.activities(workout, entries),
        )
    }
}
