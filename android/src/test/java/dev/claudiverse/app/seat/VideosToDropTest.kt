package dev.claudiverse.app.seat

import org.junit.Assert.assertEquals
import org.junit.Test

class VideosToDropTest {
    private fun drop(limit: Long, vararg files: Triple<String, Long, Long>) = videosToDrop(files.toList(), limit)

    @Test
    fun theOldestGoUntilTheRestFits() {
        val files = arrayOf(Triple("old", 40L, 1L), Triple("new", 40L, 3L), Triple("mid", 40L, 2L))
        assertEquals(emptyList<String>(), drop(120, *files))
        assertEquals(listOf("old"), drop(119, *files))
        assertEquals(listOf("mid", "old"), drop(79, *files))
        assertEquals(listOf("new", "mid", "old"), drop(0, *files))
        assertEquals(emptyList<String>(), drop(-5))
    }
}
