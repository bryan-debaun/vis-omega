package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.Entry
import dev.bryandebaun.visomega.v1.Metric
import dev.bryandebaun.visomega.v1.Tracker

/** The words on a tracker's card and in its log box. Plain functions, so they can be tested. */
object TrackerText {
    /** "Volume (oz)", but just "Pull-ups" where the unit already says what is counted. */
    fun label(metric: Metric): String {
        val same = metric.unit.filter { it.isLetter() } == metric.id.filter { it.isLetter() }
        return if (same) capital(metric.unit) else "${capital(metric.id.replace('_', ' '))} (${metric.unit})"
    }

    /** One line for each kind of workout today, such as "Running: 30 min · 5 km". */
    fun activities(tracker: Tracker, entries: List<Entry>): List<String> =
        entries.filter { it.trackerId == tracker.id && it.activity.isNotEmpty() }
            .groupBy { it.activity }
            .map { (activity, logged) ->
                val totals = tracker.metricsList.mapNotNull { m ->
                    logged.filter { it.metricId == m.id }.takeIf { it.isNotEmpty() }
                        ?.let { same -> "${number(same.sumOf { it.value })} ${m.unit}" }
                }
                "${capital(activity)}: ${totals.joinToString(" · ")}"
            }

    fun capital(text: String): String = text.replaceFirstChar { it.uppercase() }
}
