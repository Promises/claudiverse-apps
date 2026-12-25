package dev.claudiverse.approval

/**
 * At the end of a row that goes on in the next. An arrow, not a return sign:
 * the string has no line break there. Escaped inside a string, so it cannot
 * be imitated.
 */
public const val WRAP_MARK: String = "\u2192"

/** Long enough for the longest escape, ‹U+10FFFF›, and the mark. */
public const val MIN_COLUMNS: Int = 11

/**
 * Breaks shown text into rows of at most [columns] characters of a monospaced
 * font, wherever the width runs out: nothing is dropped or moved, and no word
 * is favoured. An escape is never split. There is always one row.
 *
 * A row is exactly what to draw. One that goes on ends with [WRAP_MARK] right
 * after its last character, not in the last column: an escape that did not fit
 * leaves the row short, and a gap before the mark would read as spaces.
 */
public fun wrap(runs: List<Run>, columns: Int): List<List<Run>> {
    require(columns >= MIN_COLUMNS) { "at least $MIN_COLUMNS columns" }
    // What cannot be split: an escape, or a single character.
    val atoms = runs.flatMap { r -> if (r.kind == Kind.Escape) listOf(r) else r.text.map { Run(it.toString(), r.kind) } }
    require(atoms.all { it.text.length < columns }) { "an escape wider than a row" }
    val rows = ArrayList<List<Run>>()
    var at = 0
    while (true) {
        // The rest fits: no mark is needed, so all columns are free.
        var width = 0
        var end = at
        while (end < atoms.size && width + atoms[end].text.length <= columns) width += atoms[end++].text.length
        if (end == atoms.size) {
            rows += joined(atoms.subList(at, end))
            return rows
        }
        // It does not: keep a column for the mark.
        while (width > columns - 1) width -= atoms[--end].text.length
        rows += joined(atoms.subList(at, end)) + Run(WRAP_MARK, Kind.Mark)
        at = end
    }
}
