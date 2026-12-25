@file:OptIn(ExperimentalObjCName::class)

package dev.claudiverse.approval

import kotlin.experimental.ExperimentalObjCName
import kotlin.native.ObjCName

/** What a piece of shown text is, so that a screen can give each its own colour. */
@ObjCName(swiftName = "ShownKind")
public enum class Kind {
    /** Printable ASCII, standing for itself. */
    Plain,

    /** Latin-1 letters, standing for themselves. Ó is easily taken for O on a small screen. */
    Letter,

    /** One character that is not shown as it is: ‹U+202E›. */
    Escape,

    /** Ours, not the string's: a quote around it, the mark of a row that goes on, or the end of a script's line. */
    Mark,
}

/** A piece of shown text of one [kind]. An escape or a mark is always a run of its own. */
@ObjCName(swiftName = "ShownRun")
public data class Run(val text: String, val kind: Kind)

/** Around an argument. Both are escaped inside one, so its end cannot be imitated. */
public const val OPEN_QUOTE: String = "\u201C"
public const val CLOSE_QUOTE: String = "\u201D"

/** Where a line of a script ends in a line feed. Escaped inside a string, so it cannot be imitated. */
public const val LINE_END: String = "\u00B6"

/**
 * The one way to show a string of a request. Printable ASCII and the Latin-1
 * letters stand for themselves; every other code point is shown as ‹U+XXXX›,
 * so line breaks, bidi overrides, invisible characters and look-alikes can all
 * be seen. Since ‹ is escaped too, no string can imitate an escape: two
 * different strings never look the same.
 */
public fun display(s: String): List<Run> {
    val out = ArrayList<Run>()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val paired = c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()
        val code = if (paired) 0x10000 + ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00) else c.code
        out += when (code) {
            in 0x20..0x7E -> Run(c.toString(), Kind.Plain)
            0xD7, 0xF7 -> escape(code)
            in 0xC0..0xFF -> Run(c.toString(), Kind.Letter)
            else -> escape(code)
        }
        i += if (paired) 2 else 1
    }
    return joined(out)
}

private fun escape(code: Int) = Run("\u2039U+${code.toString(16).uppercase().padStart(4, '0')}\u203A", Kind.Escape)

/** Neighbours of the same kind as one run, except escapes and marks. */
internal fun joined(runs: List<Run>): List<Run> {
    val out = ArrayList<Run>()
    val text = StringBuilder()
    runs.forEachIndexed { i, r ->
        text.append(r.text)
        val alone = r.kind == Kind.Escape || r.kind == Kind.Mark
        if (alone || runs.getOrNull(i + 1)?.kind != r.kind) { out += Run(text.toString(), r.kind); text.clear() }
    }
    return out
}

/** [s] between its quotes: how an argument, a path or a claim is shown. */
public fun displayQuoted(s: String): List<Run> =
    listOf(Run(OPEN_QUOTE, Kind.Mark)) + display(s) + Run(CLOSE_QUOTE, Kind.Mark)

/**
 * A script, one entry for each of its lines. A line feed is shown as
 * [LINE_END] right after the line's last character, so that spaces there can
 * be seen: a space after a backslash decides whether the next line is run. A
 * last line without a line feed has no mark; spaces at its end are escaped.
 */
public fun displayScript(text: String): List<List<Run>> {
    require(text.isNotEmpty()) { "an empty script" }
    val lines = text.split('\n')
    val ended = lines.dropLast(1).map { display(it) + Run(LINE_END, Kind.Mark) }
    val last = lines.last()
    if (last.isEmpty()) return ended
    val seen = last.trimEnd(' ')
    return ended.plusElement(display(seen) + List(last.length - seen.length) { escape(0x20) })
}

/** A key id in groups of four, for comparing by eye. */
public fun fingerprintGroups(keyId: String): List<String> = keyId.chunked(4)
