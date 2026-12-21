package dev.bryandebaun.visomega

import org.junit.Assert.assertEquals
import org.junit.Test

class MealsTest {
    @Test
    fun `big photos shrink to fit and keep their shape`() {
        assertEquals(1600 to 1200, Meals.fit(4080, 3060))
        assertEquals(1200 to 1600, Meals.fit(3060, 4080))
    }

    @Test
    fun `small photos stay as they are`() {
        assertEquals(800 to 600, Meals.fit(800, 600))
    }

    @Test
    fun `a label's numbers are multiplied by the servings eaten`() {
        assertEquals(460, Meals.total(230, 2.0))
        assertEquals(345, Meals.total(230, 1.5))
    }
}
