package dev.bryandebaun.visomega

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SplitTest {
    @Test
    fun `reads a split however it is typed`() {
        for (typed in listOf("2:05", "205", "2.05")) assertEquals(125.0, Split.read(typed)!!, 0.0)
        for (typed in listOf("2:05.5", "2055", "205.5")) assertEquals(125.5, Split.read(typed)!!, 1e-9)
        for (bad in listOf("", "2", "20", "2:65", "265", "x", "12:05", "0:30", "21000")) assertNull(bad, Split.read(bad))
    }

    @Test
    fun `shows it as people say it`() {
        assertEquals("2:05", Split.show(125.0))
        assertEquals("2:05.5", Split.show(125.5))
        assertEquals("2:00", Split.show(119.96))
        assertEquals(142.3, Split.read(Split.show(142.3))!!, 1e-9)
    }
}
