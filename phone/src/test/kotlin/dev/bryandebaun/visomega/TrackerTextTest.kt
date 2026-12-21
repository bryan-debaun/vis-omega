package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.entry
import dev.bryandebaun.visomega.v1.metric
import dev.bryandebaun.visomega.v1.tracker
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackerTextTest {
    private fun label(id: String, unit: String) = TrackerText.label(metric { this.id = id; this.unit = unit })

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
            TrackerText.activities(workout, entries),
        )
    }
}
