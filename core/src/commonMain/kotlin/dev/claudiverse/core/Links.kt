package dev.claudiverse.core

/**
 * Where a URL starting at [start] ends: at whitespace or a character URLs do
 * not carry in prose, then without trailing sentence punctuation, without a
 * closing bracket the URL did not open ("(see https://x.y/a)"), and without
 * the emphasis closing around it ("**https://x.y/a**"). A `*` never ends a
 * URL; `_` and `~` can, so those come off only up to the run that opened just
 * before the URL ("_https://x.y/a_", "~~https://x.y/a~~").
 */
fun linkEnd(line: String, start: Int): Int {
    var end = start
    while (end < line.length && !line[end].isWhitespace() && line[end] !in "<>\"'`") end++
    // The `_` or `~` run directly before the URL, which its own closing run may end.
    val opener = line.getOrNull(start - 1)?.takeIf { it == '_' || it == '~' }
    var closable = opener?.let { c -> line.substring(0, start).takeLastWhile { it == c }.length } ?: 0
    while (end > start) {
        val c = line[end - 1]
        val opens = when (c) { ')' -> '('; ']' -> '['; else -> null }
        when {
            c in ".,;:!?" || c == '*' -> end--
            c == opener && closable > 0 -> { end--; closable-- }
            opens != null && line.substring(start, end).count { it == opens } < line.substring(start, end).count { it == c } -> end--
            else -> break
        }
    }
    return end
}
