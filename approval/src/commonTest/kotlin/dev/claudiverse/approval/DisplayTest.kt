package dev.claudiverse.approval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DisplayTest {

    private fun shown(s: String) = displayQuoted(s).joinToString("") { it.text }

    /** The examples of PROTOCOL.md's vectors, section 3. */
    @Test
    fun theProtocolsExamples() = listOf(
        "" to "“”",
        "plain" to "“plain”",
        " two  spaces " to "“ two  spaces ”",
        "tab\there" to "“tab‹U+0009›here”",
        "line\nbreak" to "“line‹U+000A›break”",
        "\r" to "“‹U+000D›”",
        "\u0000" to "“‹U+0000›”",
        "\u001B[2K" to "“‹U+001B›[2K”",
        "æøå ÆØÅ" to "“æøå ÆØÅ”",
        "\u00D7\u00F7" to "“‹U+00D7›‹U+00F7›”",
        "\u00A0" to "“‹U+00A0›”",
        "\u00AD" to "“‹U+00AD›”",
        "\u202E" to "“‹U+202E›”",
        "\u2066" to "“‹U+2066›”",
        "\u200B" to "“‹U+200B›”",
        "\uFEFF" to "“‹U+FEFF›”",
        "\u0430" to "“‹U+0430›”",
        "a\u030A" to "“a‹U+030A›”",
        "‹U+202E›" to "“‹U+2039›U+202E‹U+203A›”",
        "“”" to "“‹U+201C›‹U+201D›”",
        "back\\slash \"quote\"" to "“back\\slash \"quote\"”",
        "\uD83D\uDE00" to "“‹U+1F600›”",
    ).forEach { (input, out) -> assertEquals(out, shown(input)) }

    @Test
    fun everyCharacterIsItselfOrAnEscapeAndNoTwoLookAlike() {
        val itself = (0x20..0x7E) + (0xC0..0xFF) - 0xD7 - 0xF7
        val seen = HashSet<String>()
        for (code in 0..0xFFFF) {
            val runs = display(code.toChar().toString())
            assertEquals(1, runs.size)
            val kind = if (code !in itself) Kind.Escape else if (code <= 0x7E) Kind.Plain else Kind.Letter
            assertEquals(kind, runs[0].kind, "U+${code.toString(16)}")
            if (code in itself) assertEquals(code.toChar().toString(), runs[0].text)
            assertTrue(seen.add(runs[0].text), "U+${code.toString(16)} looks like another")
        }
        assertEquals("‹U+10FFFF›", display("\uDBFF\uDFFF").single().text)
    }

    /** The marks around arguments and escapes, and at the end of a row, cannot come from inside. */
    @Test
    fun ourOwnMarksAreEscapedInsideAString() =
        listOf(OPEN_QUOTE, CLOSE_QUOTE, "\u2039", "\u203A", WRAP_MARK, LINE_END).forEach { assertEquals(Kind.Escape, display(it).single().kind, it) }

    @Test
    fun eachKindIsARunOfItsOwnAndEveryEscapeToo() {
        assertEquals(
            listOf(Run("ab", Kind.Plain), Run("‹U+202E›", Kind.Escape), Run("‹U+202E›", Kind.Escape), Run("c", Kind.Plain), Run("ÓÅ", Kind.Letter), Run("d", Kind.Plain)),
            display("ab\u202E\u202EcÓÅd"),
        )
        assertEquals(listOf(Run(OPEN_QUOTE, Kind.Mark), Run(CLOSE_QUOTE, Kind.Mark)), displayQuoted(""))
    }

    private fun script(s: String) = displayScript(s).map { l -> l.joinToString("") { it.text } }

    @Test
    fun aScriptIsSplitAtLineFeedsOnly() =
        assertEquals(listOf("#!/bin/sh‹U+000D›¶", "‹U+0009›echo hei‹U+2028›x¶"), script("#!/bin/sh\r\n\techo hei\u2028x\n"))

    @Test
    fun everyLineFeedIsSeen() {
        assertEquals(listOf("a¶"), script("a\n"))
        assertEquals(listOf("a¶", "¶"), script("a\n\n"))
        assertEquals(listOf("a"), script("a"))
        assertEquals(listOf("¶", "a"), script("\na"))
        assertEquals(Run(LINE_END, Kind.Mark), displayScript("a\n").single().last())
        assertFailsWith<IllegalArgumentException> { displayScript("") }
    }

    /** `echo safe \ ` runs the next line, `echo safe \` does not. */
    @Test
    fun spacesAtTheEndOfALineAreSeen() {
        assertEquals(listOf("echo safe \\ ¶", "rm x¶"), script("echo safe \\ \nrm x\n"))
        assertEquals(listOf("echo safe \\¶", "rm x¶"), script("echo safe \\\nrm x\n"))
        assertEquals(listOf("a  b‹U+0020›‹U+0020›"), script("a  b  "))
        assertEquals(listOf("¶", "‹U+0020›"), script("\n "))
        assertEquals(listOf("a ‹U+0009›"), script("a \t"))
        // One sent as text is another character than the mark.
        assertEquals(listOf("a‹U+00B6›"), script("a¶"))
    }

    @Test
    fun aFingerprintIsReadInFours() {
        val groups = fingerprintGroups("0c408b13ee67".padEnd(64, '0'))
        assertEquals(16, groups.size)
        assertEquals(listOf("0c40", "8b13", "ee67"), groups.take(3))
    }
}
