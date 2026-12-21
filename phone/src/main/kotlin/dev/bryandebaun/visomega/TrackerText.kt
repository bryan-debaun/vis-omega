package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.Entry
import dev.bryandebaun.visomega.v1.Metric
import dev.bryandebaun.visomega.v1.Tracker

/**
 * The words on a tracker's card and in its log box. The hub keeps distances in kilometers, so
 * miles are only for showing and typing. Plain functions, so they can be tested.
 */
class TrackerText(private val miles: Boolean) {
    private fun inMiles(metric: Metric) = miles && metric.unit == "km"

    private fun unit(metric: Metric) = if (inMiles(metric)) "mi" else metric.unit

    /** "Volume (oz)", but just "Pull-ups" where the unit already says what is counted. */
    fun label(metric: Metric): String {
        val same = metric.unit.filter { it.isLetter() } == metric.id.filter { it.isLetter() }
        return if (same) capital(metric.unit) else "${capital(metric.id.replace('_', ' '))} (${unit(metric)})"
    }

    /** An amount from the hub, such as "3.1 mi". */
    fun amount(metric: Metric, stored: Double): String {
        val shown = if (inMiles(metric)) stored / KM_PER_MILE else stored
        // Rounded first, so 5 miles does not come back as "5.0" after the trip through kilometers.
        return "${number(Math.round(shown * 10) / 10.0)} ${unit(metric)}"
    }

    /** Today's amount on a card, such as "62 of 100 g" when the hub has a target for the day. */
    fun today(metric: Metric, stored: Double?): String? = when {
        metric.target > 0 -> amount(metric, stored ?: 0.0).replaceFirst(" ", " of ${amount(metric, metric.target).substringBefore(' ')} ")
        else -> stored?.let { amount(metric, it) }
    }

    /** What to send the hub for a number typed under [label]. */
    fun stored(metric: Metric, typed: Double): Double = if (inMiles(metric)) typed * KM_PER_MILE else typed

    /** One line for each kind of workout today, such as "Running: 30 min · 3.1 mi". */
    fun activities(tracker: Tracker, entries: List<Entry>): List<String> =
        entries.filter { it.trackerId == tracker.id && it.activity.isNotEmpty() }
            .groupBy { it.activity }
            .map { (activity, logged) ->
                val totals = tracker.metricsList.mapNotNull { m ->
                    logged.filter { it.metricId == m.id }.takeIf { it.isNotEmpty() }
                        ?.let { same -> amount(m, same.sumOf { it.value }) }
                }
                "${capital(activity)}: ${totals.joinToString(" · ")}"
            }

    companion object {
        private const val KM_PER_MILE = 1.609344

        fun capital(text: String): String = text.replaceFirstChar { it.uppercase() }
    }
}
