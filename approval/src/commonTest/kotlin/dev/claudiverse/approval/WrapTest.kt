package dev.claudiverse.approval

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WrapTest {

    private fun rows(s: String, columns: Int) = wrap(display(s), columns).map { r -> r.runs.joinToString("") { it.text } to r.continues }

    @Test
    fun aRowThatFitsHasNoMark() {
        assertEquals(listOf("" to false), rows("", 11))
        assertEquals(listOf("12345678901" to false), rows("12345678901", 11))
    }

    @Test
    fun aLongerOneLeavesTheLastColumnForTheMark() {
        assertEquals(listOf("1234567890" to true, "12" to false), rows("123456789012", 11))
    }

    @Test
    fun spacesAreKeptWhereTheyAre() {
        // No breaking at words: that would hide how many spaces there are.
        assertEquals(listOf("rm        " to true, "   -rf /" to false), rows("rm           -rf /", 11))
    }

    @Test
    fun anEscapeIsNeverSplit() {
        assertEquals(listOf("abcde" to true, "‹U+202E›" to false), rows("abcde\u202E", 11))
        assertEquals(listOf("‹U+10FFFF›" to true, "‹U+10FFFF›" to false), rows("\uDBFF\uDFFF\uDBFF\uDFFF", MIN_COLUMNS))
    }

    @Test
    fun nothingIsLostAndNothingIsTooWide() {
        val random = Random(7)
        val alphabet = listOf("a", " ", "/", "\u202E", "\uD83D\uDE00", "\t", "å", "‹")
        repeat(2_000) {
            val s = (0 until random.nextInt(60)).joinToString("") { alphabet.random(random) }
            val columns = random.nextInt(MIN_COLUMNS, 40)
            val runs = displayQuoted(s)
            val rows = wrap(runs, columns)
            assertEquals(runs.joinToString("") { it.text }, rows.joinToString("") { r -> r.runs.joinToString("") { it.text } })
            assertEquals(runs.filter { it.escape }, rows.flatMap { it.runs }.filter { it.escape })
            rows.forEachIndexed { i, r ->
                assertEquals(i < rows.lastIndex, r.continues)
                assertTrue(r.runs.sumOf { it.text.length } + (if (r.continues) 1 else 0) <= columns)
                assertTrue(r.runs.isNotEmpty())
            }
        }
    }

    @Test
    fun aScreenTooNarrowForAnEscapeIsAnError() {
        assertFailsWith<IllegalArgumentException> { wrap(display("x"), MIN_COLUMNS - 1) }
    }
}
