package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.ChartKind
import dev.bryandebaun.visomega.v1.chart
import dev.bryandebaun.visomega.v1.chartPoint
import dev.bryandebaun.visomega.v1.chartSeries
import dev.bryandebaun.visomega.v1.link
import dev.bryandebaun.visomega.v1.linkRange
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class ChartsTest {
    // A Wednesday.
    private val today = LocalDate.parse("2026-12-30")

    private fun series(name: String, vararg points: Triple<String, Double, Int>) = chartSeries {
        this.name = name
        this.points += points.map { (day, value, count) ->
            chartPoint { this.day = day; this.value = value; this.count = count }
        }
    }

    private val sleeping = chart {
        kind = ChartKind.CHART_KIND_LINE
        unit = "bpm"
        counted = "nights"
        digits = 1
        series += series(
            "", Triple("2026-06-01", 55.0, 7), Triple("2026-11-02", 52.06, 6), Triple("2026-11-09", 51.0, 7),
            Triple("2026-11-23", 50.0, 1), Triple("2026-12-28", 49.0, 2),
        )
    }
    private val workouts = chart {
        kind = ChartKind.CHART_KIND_BARS
        unit = "min"
        counted = "workouts"
        series += series("running", Triple("2026-12-14", 60.0, 2))
        series += series("walking", Triple("2026-12-14", 185.0, 3), Triple("2026-12-21", 20.0, 1))
    }

    @Test
    fun `only the months picked are shown`() {
        fun days(range: Charts.Range) = Charts.marks(sleeping, range, today).map { it.day.toString() }
        assertEquals(listOf("2026-11-02", "2026-11-09", "2026-11-23", "2026-12-28"), days(Charts.Range.QUARTER))
        assertEquals("2026-06-01", days(Charts.Range.ALL).first())
        assertEquals(4, days(Charts.Range.HALF).size)
    }

    @Test
    fun `the chart covers all the months picked, and this whole week`() {
        val marks = Charts.marks(sleeping, Charts.Range.QUARTER, today)
        assertEquals("(2026-09-28, 2027-01-04)", Charts.span(marks, Charts.Range.QUARTER, today).toString())
        val all = Charts.marks(sleeping, Charts.Range.ALL, today)
        assertEquals("(2026-06-01, 2027-01-04)", Charts.span(all, Charts.Range.ALL, today).toString())
    }

    @Test
    fun `a missing week breaks the line`() {
        val marks = Charts.marks(sleeping, Charts.Range.QUARTER, today)
        assertEquals(listOf(2, 1, 1), Charts.runs(marks).map { it.size })
    }

    @Test
    fun `kinds of workout add up in their week`() {
        val (first, second) = Charts.marks(workouts, Charts.Range.QUARTER, today)
        assertEquals(mapOf("running" to 60.0, "walking" to 185.0), first.values)
        assertEquals("245 min, from 5 workouts", Charts.says(workouts, first))
        assertEquals("20 min, from 1 workout", Charts.says(workouts, second))
        assertEquals("2 weeks, from 6 workouts.", Charts.behind(workouts, listOf(first, second)))
    }

    @Test
    fun `each week says what is behind it, and whether it is over`() {
        val marks = Charts.marks(sleeping, Charts.Range.QUARTER, today)
        assertEquals("Week of Nov 2", Charts.whenIs(sleeping, marks.first(), today))
        assertEquals("52.1 bpm, from 6 nights", Charts.says(sleeping, marks.first()))
        assertEquals("This week so far", Charts.whenIs(sleeping, marks.last(), today))
        assertEquals("Week of Nov 2, 2026", Charts.whenIs(sleeping, marks.first(), today.plusWeeks(1)))
    }

    @Test
    fun `the axis has a few round numbers around the values`() {
        assertEquals(listOf(48.0, 50.0, 52.0, 54.0), Charts.ticks(49.0, 53.2))
        assertEquals(listOf(0.0, 100.0, 200.0, 300.0), Charts.ticks(0.0, 245.0))
        assertEquals(listOf("6.0", "6.5", "7.0", "7.5"), Charts.ticks(6.1, 7.4).let { all -> all.map { Charts.tick(it, all) } })
        assertEquals(listOf("5,000", "10,000", "15,000"), Charts.ticks(6100.0, 14200.0).let { all -> all.map { Charts.tick(it, all) } })
        for ((low, high) in listOf(50.0 to 50.0, 0.0 to 0.0, -3.0 to 4.0, 0.001 to 0.002, 0.0 to 1e6, 99.0 to 101.0)) {
            val ticks = Charts.ticks(low, high)
            assert(ticks.size in 2..5 && ticks.first() <= low && ticks.last() >= high) { "$low to $high: $ticks" }
        }
    }

    @Test
    fun `months fit under the chart, and January is the year`() {
        fun months(from: String, until: String) =
            Charts.months(LocalDate.parse(from), LocalDate.parse(until)).map(Charts::month)
        assertEquals(listOf("Oct", "Nov", "Dec", "2027"), months("2026-09-28", "2027-01-04"))
        assertEquals(listOf("2026", "Apr", "Jul", "Oct", "2027"), months("2025-12-29", "2027-01-04"))
    }

    @Test
    fun `a link says how sure it is`() {
        assertEquals("Too few points to say (12 points).", Charts.answer(link { verdict = "too few points to say"; count = 12 }))
        assertEquals(
            "Weak link: -0.25, probably between -0.41 and -0.07 (143 points).",
            Charts.answer(
                link {
                    verdict = "weak link"
                    count = 143
                    range = linkRange { strength = -0.25; low = -0.41; high = -0.07 }
                },
            ),
        )
    }
}
