package dev.claudiverse.approval

/** A piece of shown text: characters that stand for themselves, or one escape like ‹U+202E›. */
public data class Run(val text: String, val escape: Boolean)

/** Around an argument. Both are escaped inside one, so its end cannot be imitated. */
public const val OPEN_QUOTE: String = "\u201C"
public const val CLOSE_QUOTE: String = "\u201D"

/**
 * The one way to show a string of a request. Printable ASCII and the Latin-1
 * letters stand for themselves; every other code point is shown as ‹U+XXXX›,
 * so line breaks, bidi overrides, invisible characters and look-alikes can all
 * be seen. Since ‹ is escaped too, no string can imitate an escape: two
 * different strings never look the same.
 */
public fun display(s: String): List<Run> {
    val out = ArrayList<Run>()
    val plain = StringBuilder()
    fun flush() {
        if (plain.isNotEmpty()) { out += Run(plain.toString(), escape = false); plain.clear() }
    }
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val paired = c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()
        val code = if (paired) 0x10000 + ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00) else c.code
        if (standsForItself(code)) plain.append(c)
        else {
            flush()
            out += Run("\u2039U+${code.toString(16).uppercase().padStart(4, '0')}\u203A", escape = true)
        }
        i += if (paired) 2 else 1
    }
    flush()
    return out
}

/** [s] between its quotes: how an argument, a path or a claim is shown. */
public fun displayQuoted(s: String): List<Run> =
    listOf(Run(OPEN_QUOTE, escape = false)) + display(s) + Run(CLOSE_QUOTE, escape = false)

/** A script, line by line, to be numbered by the screen. Only U+000A ends a line. */
public fun displayScript(text: String): List<List<Run>> = text.split('\n').map(::display)

/** A key id in groups of four, for comparing by eye. */
public fun fingerprintGroups(keyId: String): List<String> = keyId.chunked(4)

private fun standsForItself(code: Int): Boolean =
    code in 0x20..0x7E || (code in 0xC0..0xFF && code != 0xD7 && code != 0xF7)
