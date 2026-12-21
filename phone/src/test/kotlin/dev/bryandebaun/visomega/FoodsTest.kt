package dev.bryandebaun.visomega

import dev.bryandebaun.visomega.v1.entry
import dev.bryandebaun.visomega.v1.food
import org.junit.Assert.assertEquals
import org.junit.Test

class FoodsTest {
    private val eggs = food { id = "a"; name = "Eggs"; calories = 140.0; proteinG = 12.5 }

    private fun ate(food: String, name: String, servings: Double, value: Double, metric: String = "calories") = entry {
        trackerId = "food"
        metricId = metric
        foodId = food
        foodName = name
        this.servings = servings
        this.value = value
    }

    @Test
    fun `numbers are multiplied by how many were eaten`() {
        assertEquals(listOf("calories" to 280.0, "protein" to 25.0), Foods.amounts(eggs, 2.0))
        assertEquals("70 kcal · 6.3 g protein", Foods.describe(eggs, 0.5))
    }

    @Test
    fun `a food without protein logs only its calories`() {
        val soda = food { name = "Soda"; calories = 150.0 }
        assertEquals(listOf("calories" to 150.0), Foods.amounts(soda, 1.0))
        assertEquals("150 kcal", Foods.describe(soda))
    }

    @Test
    fun `the day adds up each food, in the order they were first eaten`() {
        val newestFirst = listOf(
            ate("a", "Eggs", 0.5, 70.0),
            ate("b", "Toast", 1.0, 90.0),
            ate("a", "Eggs", 1.0, 12.5, metric = "protein"),
            ate("a", "Eggs", 1.0, 140.0),
            ate("", "", 0.0, 500.0),
        )
        assertEquals(listOf("Eggs × 1.5: 210 kcal", "Toast: 90 kcal"), Foods.eaten(newestFirst))
    }

    @Test
    fun `amounts keep a quarter`() {
        assertEquals("0.25", Foods.amount(0.25))
        assertEquals("10", Foods.amount(10.0))
    }
}
