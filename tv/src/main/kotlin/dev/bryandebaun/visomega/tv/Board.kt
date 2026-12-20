package dev.bryandebaun.visomega.tv

import dev.bryandebaun.visomega.v1.TrackerState

/** What the screen shows: a few short lines about today, and insults to rotate through. */
data class Board(val summary: List<String>, val quips: List<String>, val live: Boolean)

/** One tracker as the summary needs it. Plain values, so the wording can be tested. */
data class Item(val name: String, val state: TrackerState, val daysOff: Int)

object Summary {
    /**
     * The worst news first: overdue (with days off), then what's due today, then what's done.
     * Resting and never-started trackers are left out, because there's nothing to say about them.
     */
    fun lines(items: List<Item>): List<String> {
        val overdue = items.filter { it.state == TrackerState.TRACKER_STATE_OVERDUE }
            .sortedByDescending { it.daysOff }
            .map { "${it.name} (${it.daysOff} ${if (it.daysOff == 1) "day" else "days"} off)" }
        val due = items.filter { it.state == TrackerState.TRACKER_STATE_DUE }.map { it.name }
        val done = items.filter { it.state == TrackerState.TRACKER_STATE_DONE }.map { it.name }
        return buildList {
            if (overdue.isNotEmpty()) add("Overdue: ${overdue.joinToString(", ")}")
            if (due.isNotEmpty()) add("Due today: ${due.joinToString(", ")}")
            if (done.isNotEmpty()) add("Done: ${done.joinToString(", ")}")
        }
    }
}
