package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.Chart
import dev.bryandebaun.visomega.v1.ChartKind
import dev.bryandebaun.visomega.v1.Link
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit.DAYS
import java.time.temporal.TemporalAdjusters.previousOrSame
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** What the charts show and say, apart from the drawing. */
object Charts {
    /** How far back to look. Null means everything. */
    enum class Range(val label: String, val months: Long?) {
        QUARTER("3 months", 3),
        HALF("6 months", 6),
        ALL("All", null),
    }

    /** One place on a chart: a week or a day, with a value for each series that has one. */
    data class Mark(val day: LocalDate, val values: Map<String, Double>, val count: Int) {
        val total get() = values.values.sum()
    }

    /** The kinds of workout, always stacked in this order, and always in their own color. */
    val KINDS = listOf("walking", "soccer", "cycling", "running", "erging", "strength", "other")

    fun monday(day: LocalDate): LocalDate = day.with(previousOrSame(DayOfWeek.MONDAY))

    private fun weekly(chart: Chart) = chart.kind != ChartKind.CHART_KIND_DOTS

    /** What there is to draw in [range], oldest first. */
    fun marks(chart: Chart, range: Range, today: LocalDate): List<Mark> {
        val since = range.months?.let { monday(today.minusMonths(it)) }
        return chart.seriesList
            .flatMap { series -> series.pointsList.map { Triple(LocalDate.parse(it.day), series.name, it) } }
            .filter { (day) -> since == null || day >= since }
            .groupBy { (day) -> day }
            .map { (day, all) -> Mark(day, all.associate { (_, name, p) -> name to p.value }, all.sumOf { (_, _, p) -> p.count }) }
            .sortedBy { it.day }
    }

    /** The first day on the chart and the one after the last, in whole weeks. */
    fun span(marks: List<Mark>, range: Range, today: LocalDate): Pair<LocalDate, LocalDate> {
        val start = range.months?.let { today.minusMonths(it) } ?: marks.first().day
        return monday(start) to monday(maxOf(today, marks.last().day)).plusWeeks(1)
    }

    /** Weeks with none in between are a gap, not a line across. */
    fun runs(marks: List<Mark>): List<List<Mark>> {
        val runs = mutableListOf<MutableList<Mark>>()
        for (mark in marks) {
            val before = runs.lastOrNull()?.last()
            if (before != null && DAYS.between(before.day, mark.day) <= 7) runs.last() += mark else runs += mutableListOf(mark)
        }
        return runs
    }

    /** Round numbers around [low] to [high], at most five of them. */
    fun ticks(low: Double, high: Double): List<Double> {
        val span = if (high > low) high - low else maxOf(abs(high) * 0.1, 1.0)
        val power = 10.0.pow(floor(log10(span / 4)))
        val top = if (high > low) high else low + span
        for (step in listOf(1.0, 2.0, 5.0, 10.0, 20.0).map { it * power }) {
            // A hair of room, for values such as 0.30000000000000004.
            val first = floor(low / step + 1e-9)
            val last = ceil(top / step - 1e-9)
            if (last - first <= 4) return (first.toInt()..last.toInt()).map { it * step }
        }
        return listOf(low, top)
    }

    /** The first days of months to write under a chart, few enough to fit. */
    fun months(from: LocalDate, until: LocalDate): List<LocalDate> {
        val all = generateSequence(from.plusDays(6).withDayOfMonth(1)) { it.plusMonths(1) }
            .dropWhile { it < from }.takeWhile { it < until }.toList()
        val step = listOf(1, 2, 3, 6, 12).firstOrNull { step -> all.count { (it.monthValue - 1) % step == 0 } <= 6 } ?: 12
        return all.filter { (it.monthValue - 1) % step == 0 }
    }

    fun month(day: LocalDate): String = if (day.monthValue == 1) "${day.year}" else day.format(MONTH)

    fun number(value: Double, digits: Int): String = String.format(Locale.US, "%,.${digits}f", value)

    /** As many decimals as the steps between [ticks] need. */
    fun tick(value: Double, ticks: List<Double>): String {
        val step = if (ticks.size > 1) ticks[1] - ticks[0] else 1.0
        return number(value, maxOf(0, ceil(-log10(step) - 1e-9).toInt()))
    }

    /** Such as "6 nights", and "1 night". */
    fun many(count: Int, what: String) = "${number(count.toDouble(), 0)} ${if (count == 1) what.removeSuffix("s") else what}"

    private fun date(day: LocalDate, today: LocalDate) = day.format(if (day.year == today.year) DAY else DAY_AND_YEAR)

    /** The week or the day of [mark], and whether there is more to come. */
    fun whenIs(chart: Chart, mark: Mark, today: LocalDate): String = when {
        !weekly(chart) -> date(mark.day, today)
        mark.day == monday(today) -> "This week so far"
        else -> "Week of ${date(mark.day, today)}"
    }

    /** Such as "52.1 bpm, from 6 nights". */
    fun says(chart: Chart, mark: Mark): String {
        val value = "${number(mark.total, chart.digits)} ${chart.unit}"
        return if (chart.counted.isEmpty()) value else "$value, from ${many(mark.count, chart.counted)}"
    }

    /** How much is behind the whole chart. */
    fun behind(chart: Chart, marks: List<Mark>): String =
        if (weekly(chart)) {
            "${many(marks.size, "weeks")}, from ${many(marks.sumOf { it.count }, chart.counted)}."
        } else {
            "${many(marks.size, "days")}."
        }

    /** The answer to a link's question, with the number of points, and the range when there is one. */
    fun answer(link: Link): String {
        val points = many(link.count, "points")
        val verdict = TrackerText.capital(link.verdict)
        if (!link.hasRange()) return "$verdict ($points)."
        val r = link.range
        return "$verdict: ${signed(r.strength)}, probably between ${signed(r.low)} and ${signed(r.high)} ($points)."
    }

    private fun signed(value: Double) = String.format(Locale.US, "%.2f", value).let { if (it == "-0.00") "0.00" else it }

    private val MONTH = DateTimeFormatter.ofPattern("MMM", Locale.US)
    private val DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)
    private val DAY_AND_YEAR = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    fun day(day: String, today: LocalDate) = date(LocalDate.parse(day), today)
}
