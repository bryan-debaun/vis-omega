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
