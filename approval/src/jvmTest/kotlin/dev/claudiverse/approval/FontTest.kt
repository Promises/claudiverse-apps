package dev.claudiverse.approval

import java.awt.Font
import java.awt.font.FontRenderContext
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The bundled font: unchanged from its release, complete, and really one width. */
class FontTest {

    private val file = File(System.getProperty("approval.font"))
    private val font: Font = Font.createFont(Font.TRUETYPE_FONT, file).deriveFont(1000f)
    private val context = FontRenderContext(null, true, true)

    /** Everything a screen can draw for a request. */
    private val shown = ((0x20..0xFF).map { it.toChar().toString() }.flatMap(::display).flatMap { it.text.toList() } +
        (OPEN_QUOTE + CLOSE_QUOTE + WRAP_MARK + LINE_END).toList()).toSet()

    @Test
    fun itIsTheReleasedFile() {
        // JetBrainsMono-2.304.zip, fonts/ttf/JetBrainsMonoNL-Regular.ttf.
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("fb3b2575d7b0657359707993288f12a7360344d39387bb26050e276d61f6bd2a", hash)
    }

    @Test
    fun everyCharacterHasAGlyphOfTheSameWidth() {
        assertTrue(shown.size > 150)
        shown.forEach { assertTrue(font.canDisplay(it), "no glyph for U+%04X".format(it.code)) }
        val widths = shown.associateWith { font.getStringBounds(it.toString(), context).width }
        assertEquals(1, widths.values.toSet().size, "widths differ: ${widths.entries.distinctBy { it.value }}")
    }

    /** The usual JetBrains Mono draws "!=" or "->" as one sign: this "NL" cut must not. */
    @Test
    fun noTwoCharactersAreDrawnAsOne() {
        val chars = (0x21..0x7E).map { it.toChar() }
        for (a in chars) for (b in chars) {
            val pair = font.layoutGlyphVector(context, charArrayOf(a, b), 0, 2, Font.LAYOUT_LEFT_TO_RIGHT)
            val alone = charArrayOf(a, b).map { font.createGlyphVector(context, charArrayOf(it)).getGlyphCode(0) }
            assertEquals(alone, (0 until pair.numGlyphs).map { pair.getGlyphCode(it) }, "$a$b")
        }
    }

    /** The drawn shapes, not the glyph numbers: two glyphs could be drawn alike. */
    @Test
    fun noTwoCharactersAreDrawnAlike() {
        fun shape(c: Char): List<List<Double>> {
            val out = ArrayList<List<Double>>()
            val at = font.createGlyphVector(context, charArrayOf(c)).outline.getPathIterator(null)
            val xy = DoubleArray(6)
            while (!at.isDone) {
                xy.fill(0.0)
                out += listOf(at.currentSegment(xy).toDouble()) + xy.toList()
                at.next()
            }
            return out
        }
        val visible = shown - ' '
        val same = visible.groupBy(::shape).values.filter { it.size > 1 }
        assertEquals(emptyList(), same)
        assertTrue(shape(' ').isEmpty() && visible.none { shape(it).isEmpty() }, "only a space is blank")
    }
}
