package dev.claudiverse.core

import kotlinx.serialization.json.JsonObject

/** A file of a seat's machine, brought to the server's store: fetch [url] with [Api.download]. */
data class SeatMedia(
    /** Server-relative, "/api/files/<id>". The id is that of the content, so a url never changes its bytes. */
    val url: String,
    val mediaType: String,
    val size: Long?,
    val name: String,
) {
    companion object {
        fun from(o: JsonObject) = SeatMedia(o.requireStr("url"), o.text("media_type"), o.long("size"), o.text("name"))
    }
}

/**
 * The videos a seat's message names, as it wrote their paths: each once, in
 * order. Seats write "the clip is `~/clips/lorem-480p.webm`"; nothing else
 * says that there is one. Whether the file is there is known only once it is
 * asked for.
 *
 * In backticks a path may have spaces and may be a bare file name. Outside
 * them it needs a slash and ends at a space, unless it is in quotes or has a
 * line to itself. That line may be in a code block, which is how a seat gives
 * a path to copy; the rest of a code block, web links and commands are left
 * alone.
 */
fun mediaPaths(text: String): List<String> {
    if (!mediaName.containsMatchIn(text)) return emptyList()
    val found = LinkedHashSet<String>()
    var fenced = false
    for (line in text.lineSequence()) {
        if (line.trimStart().startsWith("```")) { fenced = !fenced; continue }
        val whole = line.trim().let { if (it.length > 2 && it.first() == it.last() && it.first() in "\"'") it.substring(1, it.length - 1) else it }
        if ((whole.startsWith("/") || whole.startsWith("~/")) && isQuotedPath(whole)) { found += whole; continue }
        if (fenced) continue
        // Odd pieces are between backticks. An unpaired one is no quote: what follows is plain text.
        val pieces = line.split('`')
        pieces.forEachIndexed { i, piece ->
            if (i % 2 == 1 && i < pieces.lastIndex) {
                if (isQuotedPath(piece)) found += piece
            } else {
                val rest = quoted.replace(piece) { q ->
                    val path = q.groupValues[1]
                    if ('/' in path && isQuotedPath(path)) { found += path; " " } else q.value
                }
                barePath.findAll(rest).map { it.value }.filterTo(found) { '/' in it && "://" !in it && hasName(it) }
            }
        }
    }
    return found.toList()
}

private val mediaName = Regex("""\.(webm|mp4)\b""", RegexOption.IGNORE_CASE)
/** Begins only where a word does: tried at every character, a long run without spaces costs its length squared. */
private val barePath = Regex("""(?<![^\s*"'<>()\[\]|])[^\s*"'<>()\[\]|]+\.(?:webm|mp4)(?![\w/])""", RegexOption.IGNORE_CASE)
private val quoted = Regex("\"([^\"]+)\"")
private val option = Regex(""" --?\w""")
private val endsEarlier = Regex("""\.(?:webm|mp4)[,;:]? """, RegexOption.IGNORE_CASE)
private val quotedPath = Regex("""[^"'*?<>|{}=]+\.(?:webm|mp4)""", RegexOption.IGNORE_CASE)

private fun isQuotedPath(s: String): Boolean {
    if (!quotedPath.matches(s) || "://" in s || s != s.trim() || !hasName(s)) return false
    // With spaces it could be a command, or two paths: one path has its first slash before them, no options, and one end.
    val space = s.indexOf(' ')
    return space < 0 || (s.indexOf('/') in 0 until space && !option.containsMatchIn(s) && !endsEarlier.containsMatchIn(s))
}

/** Not just the extension, as in "the .webm" or "a/.mp4". */
private fun hasName(path: String) = path.substringAfterLast('/').substringBeforeLast('.').isNotEmpty()
