package dev.bryandebaun.visomega.tv

import dev.bryandebaun.visomega.v1.TrackerState
import org.junit.Assert.assertEquals
import org.junit.Test

class SummaryTest {
    @Test
    fun `worst news first, most days off first`() {
        val lines = Summary.lines(
            listOf(
                Item("Workout", TrackerState.TRACKER_STATE_DONE, 0),
                Item("Sleep", TrackerState.TRACKER_STATE_OVERDUE, 1),
                Item("Pushups", TrackerState.TRACKER_STATE_DUE, 0),
                Item("Music practice", TrackerState.TRACKER_STATE_OVERDUE, 4),
            ),
        )
        assertEquals(
            listOf(
                "Overdue: Music practice (4 days off), Sleep (1 day off)",
                "Due today: Pushups",
                "Done: Workout",
            ),
            lines,
        )
    }

    @Test
    fun `says nothing about resting or never-started trackers`() {
        val lines = Summary.lines(
            listOf(
                Item("Weight", TrackerState.TRACKER_STATE_RESTING, 2),
                Item("Italian", TrackerState.TRACKER_STATE_NOT_STARTED, 0),
            ),
        )
        assertEquals(emptyList<String>(), lines)
    }
}
