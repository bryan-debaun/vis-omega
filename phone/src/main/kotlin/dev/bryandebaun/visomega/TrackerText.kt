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
    fun amount(metric: Metric, stored: Double): String = "${number(shown(metric, stored))} ${unit(metric)}"

    /** An amount from the hub in the unit typed, rounded so 5 miles does not come back as 5.0001. */
    fun shown(metric: Metric, stored: Double): Double {
        val shown = if (inMiles(metric)) stored / KM_PER_MILE else stored
        return Math.round(shown * 10) / 10.0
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

    /** One line for each exercise today, such as "Pull-ups: 3 × 10, 1 × 8". [entries] are newest first. */
    fun sets(tracker: Tracker, entries: List<Entry>): List<String> =
        tracker.metricsList.filter { it.sets }.flatMap { m ->
            entries.asReversed().filter { it.trackerId == tracker.id && it.metricId == m.id }
                // A metric of its own already names the exercise, picked from the list or not.
                .groupBy { if (m.byExercise) it.exerciseName else label(m) }
                .map { (name, done) ->
                    "$name: ${runs(done.map { it.value })}${if (m.byExercise && m.unit != "reps") " ${m.unit}" else ""}"
                }
        }

    companion object {
        const val MAX_SETS = 20

        /** "3 × 10, 1 × 8" for sets of 10, 10, 10 and 8. */
        fun runs(amounts: List<Double>): String {
            val runs = mutableListOf<Pair<Int, Double>>()
            for (amount in amounts) {
                val last = runs.lastOrNull()
                if (last?.second == amount) runs[runs.lastIndex] = last.first + 1 to amount else runs += 1 to amount
            }
            return runs.joinToString { (sets, amount) -> "$sets × ${number(amount)}" }
        }

        /**
         * One amount for each set. No sets typed means one. Empty when nothing was typed, and null
         * when what was typed can't be logged, such as sets without reps.
         */
        fun eachSet(sets: String, reps: String): List<Double>? {
            if (sets.isBlank() && reps.isBlank()) return emptyList()
            val count = if (sets.isBlank()) 1 else sets.toIntOrNull()?.takeIf { it in 1..MAX_SETS }
            val each = reps.toIntOrNull()?.takeIf { it > 0 }
            return if (count == null || each == null) null else List(count) { each.toDouble() }
        }

        const val KM_PER_MILE = 1.609344

        fun capital(text: String): String = text.replaceFirstChar { it.uppercase() }
    }
}
