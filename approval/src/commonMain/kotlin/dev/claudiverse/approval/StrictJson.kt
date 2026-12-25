package dev.claudiverse.approval

/** A message that is not what the protocol allows. Never shown as something to approve. */
public class MalformedMessage(message: String) : Exception(message)

/** A JSON value as the protocol uses them: there is no null, and numbers are integers. */
public sealed interface JsonValue {
    public data class Text(val value: String) : JsonValue
    public data class Number(val value: Long) : JsonValue
    public data class Bool(val value: Boolean) : JsonValue
    public data class Items(val values: List<JsonValue>) : JsonValue
    public data class Fields(val values: Map<String, JsonValue>) : JsonValue
}

/**
 * Reads one JSON object, refusing everything two readers could understand
 * differently: invalid UTF-8, a byte order mark, a name that occurs twice, an
 * unpaired surrogate, a fraction or exponent, a number of 2^53 or more, null,
 * and anything but white space after the object.
 */
public fun parseStrictJson(bytes: ByteArray): JsonValue.Fields {
    val text = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        throw MalformedMessage("not UTF-8")
    }
    return StrictJson(text).document()
}

/**
 * An object's fields by name: exactly [names], none missing and none unknown.
 * Names are compared as they are, so another case is another name.
 */
public fun JsonValue.Fields.exactly(names: Set<String>): Map<String, JsonValue> {
    (names - values.keys).firstOrNull()?.let { throw MalformedMessage("\"$it\" is missing") }
    if (values.size != names.size) throw MalformedMessage("an unknown name")
    return values
}

private class StrictJson(private val text: String) {
    private var at = 0

    fun document(): JsonValue.Fields {
        space()
        if (peek() != '{') fail("not an object")
        val value = fields(depth = 1)
        space()
        if (at != text.length) fail("something after the object")
        return value
    }

    private fun value(depth: Int): JsonValue = when (peek()) {
        '{' -> fields(depth + 1)
        '[' -> items(depth + 1)
        '"' -> JsonValue.Text(string())
        't' -> { word("true"); JsonValue.Bool(true) }
        'f' -> { word("false"); JsonValue.Bool(false) }
        '-', in '0'..'9' -> number()
        else -> fail("not a value the protocol has")
    }

    private fun fields(depth: Int): JsonValue.Fields {
        if (depth > MAX_DEPTH) fail("nested too deep")
        expect('{')
        val out = LinkedHashMap<String, JsonValue>()
        space()
        if (peek() == '}') { at++; return JsonValue.Fields(out) }
        while (true) {
            space()
            val name = string()
            if (name in out) fail("a name occurs twice")
            space(); expect(':'); space()
            out[name] = value(depth)
            space()
            when (next()) {
                ',' -> Unit
                '}' -> return JsonValue.Fields(out)
                else -> fail("a comma or } is missing")
            }
        }
    }

    private fun items(depth: Int): JsonValue.Items {
        if (depth > MAX_DEPTH) fail("nested too deep")
        expect('[')
        val out = ArrayList<JsonValue>()
        space()
        if (peek() == ']') { at++; return JsonValue.Items(out) }
        while (true) {
            space()
            out += value(depth)
            space()
            when (next()) {
                ',' -> Unit
                ']' -> return JsonValue.Items(out)
                else -> fail("a comma or ] is missing")
            }
        }
    }

    private fun number(): JsonValue.Number {
        val start = at
        if (peek() == '-') at++
        val digits = at
        while (peek() in '0'..'9') at++
        val length = at - digits
        if (length == 0 || (length > 1 && text[digits] == '0')) fail("not a number")
        if (peek() == '.' || peek() == 'e' || peek() == 'E') fail("not an integer")
        // Sixteen digits always fit in a Long; more are over the limit anyway.
        val n = if (length > 16) null else text.substring(start, at).toLong()
        if (n == null || n > MAX_INTEGER || n < -MAX_INTEGER) fail("a number of 2^53 or more")
        return JsonValue.Number(n)
    }

    private fun string(): String {
        expect('"')
        val out = StringBuilder()
        while (true) {
            val c = next()
            when {
                c == '"' -> return out.toString()
                c == '\\' -> escape(out)
                c < ' ' -> fail("a control character in a string")
                else -> out.append(c)
            }
        }
    }

    private fun escape(out: StringBuilder) {
        when (next()) {
            '"' -> out.append('"')
            '\\' -> out.append('\\')
            '/' -> out.append('/')
            'b' -> out.append('\b')
            'f' -> out.append('\u000C')
            'n' -> out.append('\n')
            'r' -> out.append('\r')
            't' -> out.append('\t')
            'u' -> {
                val unit = hex4()
                when {
                    unit.isLowSurrogate() -> fail("an unpaired surrogate")
                    unit.isHighSurrogate() -> {
                        if (next() != '\\' || next() != 'u') fail("an unpaired surrogate")
                        val low = hex4()
                        if (!low.isLowSurrogate()) fail("an unpaired surrogate")
                        out.append(unit).append(low)
                    }
                    else -> out.append(unit)
                }
            }
            else -> fail("an unknown escape")
        }
    }

    private fun hex4(): Char {
        var n = 0
        repeat(4) {
            n = n * 16 + when (val c = next()) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> fail("not a hex digit")
            }
        }
        return n.toChar()
    }

    private fun space() {
        while (at < text.length && (text[at] == ' ' || text[at] == '\n' || text[at] == '\r' || text[at] == '\t')) at++
    }

    private fun word(w: String) {
        if (!text.startsWith(w, at)) fail("not a value the protocol has")
        at += w.length
    }

    private fun peek(): Char? = text.getOrNull(at)

    private fun next(): Char = text.getOrNull(at++) ?: fail("cut off")

    private fun expect(c: Char) {
        if (next() != c) fail("$c is missing")
    }

    // The place, never the text: a message about a bad string must not carry the string.
    private fun fail(why: String): Nothing = throw MalformedMessage("$why, at character $at")

    private companion object {
        const val MAX_DEPTH = 8
        const val MAX_INTEGER = (1L shl 53) - 1
    }
}
