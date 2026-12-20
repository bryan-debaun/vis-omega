package dev.bryandebaun.visomega.tv

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoastTest {
    private val lines = (0 until 5_000).map { Roast.line(Random(it)) }

    @Test
    fun everySlotIsFilled() = lines.forEach { assertFalse(it, it.contains('{') || it.contains('}')) }

    @Test
    fun sameSeedGivesTheSameLine() = assertEquals(Roast.line(Random(42)), Roast.line(Random(42)))

    @Test
    fun thereIsPlentyOfVariety() = assertTrue(lines.toSet().size > 200)

    @Test
    fun grammarSurvivesPluralGear() = lines.forEach { assertFalse(it, it.contains("shoes misses")) }
}
