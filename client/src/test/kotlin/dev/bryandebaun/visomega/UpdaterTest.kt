package dev.bryandebaun.visomega

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdaterTest {
    @Test
    fun `checksums are written the way the hub writes them`() {
        assertEquals("00ff0a", Updater.hex(byteArrayOf(0, -1, 10)))
    }
}
