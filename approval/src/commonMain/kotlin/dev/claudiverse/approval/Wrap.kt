package dev.claudiverse.approval

/**
 * At the end of a row that goes on in the next. An arrow, not a return sign:
 * the string has no line break there. Escaped inside a string, so it cannot
 * be imitated.
 */
public const val WRAP_MARK: String = "\u2192"

/** Long enough for the longest escape, ‹U+10FFFF›, and the mark. */
public const val MIN_COLUMNS: Int = 11

/** One row on the screen; when [continues], [WRAP_MARK] is drawn in its last column. */
public data class Row(val runs: List<Run>, val continues: Boolean)

/**
 * Breaks shown text into rows of at most [columns] characters of a monospaced
 * font, wherever the width runs out: nothing is dropped, moved or joined, and
 * no word is favoured. An escape is never split. There is always one row.
 */
public fun wrap(runs: List<Run>, columns: Int): List<Row> {
    require(columns >= MIN_COLUMNS) { "at least $MIN_COLUMNS columns" }
    // What cannot be split: an escape, or a single character.
    val atoms = runs.flatMap { r -> if (r.escape) listOf(r) else r.text.map { Run(it.toString(), escape = false) } }
    val rows = ArrayList<Row>()
    var at = 0
    while (true) {
        // The rest fits: no mark is needed, so all columns are free.
        var width = 0
        var end = at
        while (end < atoms.size && width + atoms[end].text.length <= columns) width += atoms[end++].text.length
        if (end == atoms.size) {
            rows += Row(joined(atoms.subList(at, end)), continues = false)
            return rows
        }
        // It does not: keep the last column for the mark.
        while (width > columns - 1) width -= atoms[--end].text.length
        rows += Row(joined(atoms.subList(at, end)), continues = true)
        at = end
    }
}

private fun joined(atoms: List<Run>): List<Run> {
    val out = ArrayList<Run>()
    val plain = StringBuilder()
    for (a in atoms) {
        if (!a.escape) { plain.append(a.text); continue }
        if (plain.isNotEmpty()) { out += Run(plain.toString(), escape = false); plain.clear() }
        out += a
    }
    if (plain.isNotEmpty()) out += Run(plain.toString(), escape = false)
    return out
}
