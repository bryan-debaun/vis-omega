package dev.bryandebaun.visomega

import com.google.protobuf.timestamp
import dev.bryandebaun.visomega.v1.Entry
import dev.bryandebaun.visomega.v1.entry
import dev.bryandebaun.visomega.v1.metric
import dev.bryandebaun.visomega.v1.tracker
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DayTest {
    private val zone = ZoneId.of("America/Chicago")
    private val text = TrackerText(miles = false)
    private val food = tracker {
        id = "food"
        name = "Food"
        metrics += metric { id = "calories"; unit = "kcal" }
        metrics += metric { id = "protein"; unit = "g" }
    }

    private fun at(hhmm: String, plusMs: Int = 0) = timestamp {
        val instant = LocalDate.of(2026, 12, 21).atTime(LocalTime.parse(hhmm)).atZone(zone).toInstant()
        seconds = instant.epochSecond
        nanos = plusMs * 1_000_000
    }

    private fun ate(
        hhmm: String,
        metric: String,
        value: Double,
        name: String = "",
        meal: String = "",
        plusMs: Int = 0,
        source: String = "phone",
    ): Entry = entry {
        id = "$hhmm-$metric-$plusMs"
        trackerId = "food"
        metricId = metric
        this.value = value
        occurredAt = at(hhmm, plusMs)
        if (name.isNotEmpty()) {
            foodId = name.lowercase()
            foodName = name
            servings = 2.0
        }
        this.meal = meal
        this.source = source
    }

    @Test
    fun `the clock guesses the meal`() {
        assertEquals(Meal.SNACK, Meal.at(LocalTime.of(3, 59)))
        assertEquals(Meal.BREAKFAST, Meal.at(LocalTime.of(7, 30)))
        assertEquals(Meal.LUNCH, Meal.at(LocalTime.of(11, 0)))
        assertEquals(Meal.DINNER, Meal.at(LocalTime.of(18, 45)))
        assertEquals(Meal.SNACK, Meal.at(LocalTime.of(22, 0)))
    }

    @Test
    fun `calories and protein logged together are one thing eaten`() {
        val newestFirst = listOf(
            ate("12:30", "protein", 40.0, name = "Chicken bowl"),
            ate("12:30", "calories", 620.0, name = "Chicken bowl"),
            // Typed in by hand before both shared one time: a few milliseconds apart.
            ate("08:00", "protein", 12.0, plusMs = 7),
            ate("08:00", "calories", 300.0),
        )
        val logged = Day.logged("food", newestFirst)
        assertEquals(2, logged.size)
        assertEquals("Chicken bowl × 2", Day.title(logged[0], food, text))
        assertEquals("620 kcal · 40 g", Day.amounts(logged[0], food, text))
        assertEquals("Food", Day.title(logged[1], food, text))
        assertEquals("300 kcal · 12 g", Day.amounts(logged[1], food, text))
    }

    @Test
    fun `food goes in the meal it was put in, or else by the time`() {
        val newestFirst = listOf(
            ate("21:30", "calories", 200.0, meal = "snack"),
            ate("19:00", "calories", 700.0),
            ate("10:45", "calories", 450.0, meal = "lunch"),
            ate("07:15", "calories", 300.0),
        )
        val meals = Day.meals(Day.logged("food", newestFirst), zone)
        assertEquals(listOf(Meal.BREAKFAST, Meal.LUNCH, Meal.DINNER, Meal.SNACK), meals.map { it.first })
        assertEquals("450 kcal", Day.totals(meals[1].second, food, text))
    }

    @Test
    fun `meals with nothing in them are left out`() {
        val meals = Day.meals(Day.logged("food", listOf(ate("13:00", "calories", 500.0))), zone)
        assertEquals(listOf(Meal.LUNCH), meals.map { it.first })
    }

    @Test
    fun `sets logged at once show together`() {
        val strength = tracker {
            id = "strength"
            name = "Strength"
            metrics += metric { id = "pullups"; unit = "pull-ups"; sets = true }
        }
        val sets = listOf(8.0, 10.0, 10.0).map { reps ->
            entry {
                id = "set-$reps-${next()}"
                trackerId = "strength"
                metricId = "pullups"
                value = reps
                occurredAt = at("17:00")
                source = "phone"
            }
        }
        val logged = Day.logged("strength", sets)
        assertEquals(1, logged.size)
        assertEquals("Pull-ups: 10, 10, 8", Day.amounts(logged.single(), strength, text))
    }

    @Test
    fun `changing only the amount keeps the time, so sets stay in order`() {
        val e = ate("12:30", "calories", 1.0, plusMs = 250)
        val exact = Instant.ofEpochSecond(e.occurredAt.seconds, e.occurredAt.nanos.toLong())
        assertEquals(exact, Day.moved(e, zone, LocalTime.of(12, 30)))
        assertEquals(Day.sameDay(exact, zone, LocalTime.of(12, 31)), Day.moved(e, zone, LocalTime.of(12, 31)))
    }

    @Test
    fun `two exercises logged in the same second stay apart`() {
        val strength = tracker {
            id = "strength"
            name = "Strength"
            metrics += metric { id = "reps"; unit = "reps"; sets = true; byExercise = true }
        }
        val sets = listOf("V-Up" to 5.0, "Crunch" to 10.0, "Crunch" to 12.0).map { (name, reps) ->
            entry {
                id = "set-${next()}"
                trackerId = "strength"
                metricId = "reps"
                value = reps
                occurredAt = at("17:00")
                exerciseId = name
                exerciseName = name
            }
        }
        val logged = Day.logged("strength", sets)
        assertEquals(listOf("V-Up", "Crunch"), logged.map { Day.title(it, strength, text) })
        assertEquals(listOf("5 reps", "12, 10 reps"), logged.map { Day.amounts(it, strength, text) })
    }

    @Test
    fun `only what was typed on a phone can be changed`() {
        assertTrue(Day.logged("food", listOf(ate("12:00", "calories", 1.0))).single().byHand)
        assertFalse(Day.logged("food", listOf(ate("12:00", "calories", 1.0, source = "fitbit"))).single().byHand)
    }

    @Test
    fun `moving the same entry twice to the same meal sends the same id`() {
        val e = ate("12:00", "calories", 1.0)
        assertEquals(Day.moveId(e, Meal.DINNER), Day.moveId(e, Meal.DINNER))
        assertFalse(Day.moveId(e, Meal.DINNER) == Day.moveId(e, Meal.LUNCH))
    }

    @Test
    fun `a food eaten again in another amount keeps what one serving was`() {
        val bowl = ate("12:30", "calories", 1240.0, name = "Chicken bowl")
        assertEquals(620.0, Day.scaled(bowl, 1.0), 0.0)
        assertEquals(310.0, Day.scaled(bowl, 0.5), 0.0)
    }

    @Test
    fun `a new time stays on the same day`() {
        val lunch = Instant.ofEpochSecond(at("12:30").seconds)
        val earlier = Day.sameDay(lunch, zone, LocalTime.of(11, 5))
        assertEquals(LocalDate.of(2026, 12, 21).atTime(11, 5).atZone(zone).toInstant(), earlier)
    }

    @Test
    fun `the same change twice sends the same id, and another change a new one`() {
        val e = ate("12:00", "calories", 300.0)
        val now = Instant.ofEpochSecond(at("12:00").seconds)
        assertEquals(Day.editId(e, 350.0, 0.0, now), Day.editId(e, 350.0, 0.0, now))
        assertFalse(Day.editId(e, 350.0, 0.0, now) == Day.editId(e, 400.0, 0.0, now))
        assertFalse(Day.editId(e, 350.0, 0.0, now) == Day.editId(e, 350.0, 0.0, now.plusSeconds(60)))
    }

    @Test
    fun `days are named the way people say them`() {
        val today = LocalDate.of(2026, 12, 24)
        assertEquals("Today", Day.name(today, today))
        assertEquals("Yesterday", Day.name(today.minusDays(1), today))
        assertEquals("Tue, Dec 22", Day.name(today.minusDays(2), today))
    }

    @Test
    fun `a dinner filled in for last night lands on last night`() {
        val at = Day.on(LocalDate.of(2026, 12, 23), Meal.DINNER.usual.hour, 45, zone)
        val local = at.atZone(zone)
        assertEquals(LocalDate.of(2026, 12, 23), local.toLocalDate())
        assertEquals(LocalTime.of(19, 45), local.toLocalTime())
        assertEquals(Meal.DINNER, Meal.at(local.toLocalTime()))
    }

    private var count = 0

    private fun next() = count++
}
