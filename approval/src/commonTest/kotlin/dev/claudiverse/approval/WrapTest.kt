package dev.claudiverse.approval

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WrapTest {

    private fun rows(runs: List<Run>, columns: Int) = wrap(runs, columns).map { r -> r.joinToString("") { it.text } }
    private fun rows(s: String, columns: Int) = rows(display(s), columns)

    @Test
    fun aRowThatFitsHasNoMark() {
        assertEquals(listOf(""), rows("", 11))
        assertEquals(listOf("12345678901"), rows("12345678901", 11))
    }

    @Test
    fun aLongerOneKeepsAColumnForTheMark() {
        assertEquals(listOf("1234567890→", "12"), rows("123456789012", 11))
        assertEquals(Run(WRAP_MARK, Kind.Mark), wrap(display("123456789012"), 11).first().last())
    }

    @Test
    fun spacesAreKeptWhereTheyAre() {
        // No breaking at words: that would hide how many spaces there are.
        assertEquals(listOf("rm        →", "   -rf /"), rows("rm           -rf /", 11))
    }

    @Test
    fun anEscapeIsNeverSplitAndTheMarkFollowsAtOnce() {
        assertEquals(listOf("abcde→", "‹U+202E›"), rows("abcde\u202E", 11))
        assertEquals(listOf("‹U+10FFFF›→", "‹U+10FFFF›"), rows("\uDBFF\uDFFF\uDBFF\uDFFF", MIN_COLUMNS))
    }

    /**
     * What the eye gets: rows without their trailing spaces, which nobody can
     * see. Found in review: with the mark in the last column, "/srv/a" and
     * "/srv/a   " before an escape gave one and the same screen.
     */
    @Test
    fun twoStringsNeverGiveTheSameScreen() {
        val alphabet = listOf("a", " ", "\u202E", "→")
        var tails = listOf("")
        val all = ArrayList(tails)
        repeat(5) { tails = tails.flatMap { t -> alphabet.map { t + it } }; all += tails }
        for (columns in listOf(11, 12, 14, 17)) for (head in listOf("", "/srv/a", "/srv/abcdef")) {
            val screens = HashMap<String, String>()
            for (tail in all) {
                val s = head + tail
                val screen = rows(displayQuoted(s), columns).joinToString("\n") { it.trimEnd(' ') }
                assertNull(screens.put(screen, s), "at $columns columns this screen shows two strings:\n$screen")
            }
        }
    }

    @Test
    fun twoScriptsNeverGiveTheSameScreen() {
        val alphabet = listOf("a", " ", "\n", "\u202E", "¶")
        var tails = listOf("")
        val all = ArrayList<String>()
        repeat(5) { tails = tails.flatMap { t -> alphabet.map { t + it } }; all += tails }
        for (columns in listOf(11, 12, 14)) for (head in listOf("", "echo \\", "echo safe \\")) {
            val screens = HashMap<String, String>()
            for (tail in all) {
                val s = head + tail
                val screen = displayScript(s).flatMap { rows(it, columns) }.joinToString("\n") { it.trimEnd(' ') }
                assertNull(screens.put(screen, s), "at $columns columns this screen shows two scripts:\n$screen")
            }
        }
    }

    /** The line fills the row, and only its end mark is too much. */
    @Test
    fun anEndMarkThatDoesNotFitWrapsLikeText() {
        assertEquals(listOf("1234567890¶"), rows(displayScript("1234567890\n").single(), 11))
        assertEquals(listOf("1234567890→", "1¶"), rows(displayScript("12345678901\n").single(), 11))
        assertEquals(listOf("‹U+10FFFF›¶"), rows(displayScript("\uDBFF\uDFFF\n").single(), MIN_COLUMNS))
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
            rows.dropLast(1).forEach { assertEquals(Run(WRAP_MARK, Kind.Mark), it.last()) }
            assertTrue(rows.last().none { it.text == WRAP_MARK })
            val back = rows.flatMapIndexed { i, r -> if (i < rows.lastIndex) r.dropLast(1) else r }
            assertEquals(runs.joinToString("") { it.text }, back.joinToString("") { it.text })
            assertEquals(runs.filter { it.kind == Kind.Escape }, back.filter { it.kind == Kind.Escape })
            rows.forEach { r ->
                assertTrue(r.sumOf { it.text.length } <= columns)
                assertTrue(r.isNotEmpty())
            }
        }
    }

    @Test
    fun whatCannotFitIsAnErrorNotALoop() {
        assertFailsWith<IllegalArgumentException> { wrap(display("x"), MIN_COLUMNS - 1) }
        assertFailsWith<IllegalArgumentException> { wrap(listOf(Run("x".repeat(11), Kind.Escape)), 11) }
        assertEquals(1, wrap(listOf(Run("x".repeat(10), Kind.Escape)), 11).size)
    }
}
