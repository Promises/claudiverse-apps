package dev.claudiverse.approval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StrictJsonTest {

    private fun parse(s: String) = parseStrictJson(s.encodeToByteArray())
    private fun one(json: String): JsonValue = parse("""{"a":$json}""").values.getValue("a")

    private fun refused(why: String, vararg inputs: String) = inputs.forEach { s ->
        val e = assertFailsWith<MalformedMessage>("accepted: $s") { parse(s) }
        assertTrue(why in e.message!!, "$s was refused for another reason: ${e.message}")
    }

    @Test
    fun whatTheProtocolUsesIsRead() {
        val v = parse(" {\"s\":\"x\",\"n\":12,\"t\":true,\"f\":false,\"l\":[1,\"b\"],\"o\":{},\"e\":[]}\r\n\t").values
        assertEquals(JsonValue.Text("x"), v["s"])
        assertEquals(JsonValue.Number(12), v["n"])
        assertEquals(JsonValue.Bool(true), v["t"])
        assertEquals(JsonValue.Bool(false), v["f"])
        assertEquals(JsonValue.Items(listOf(JsonValue.Number(1), JsonValue.Text("b"))), v["l"])
        assertEquals(JsonValue.Fields(emptyMap()), v["o"])
        assertEquals(JsonValue.Items(emptyList()), v["e"])
    }

    @Test
    fun stringsKeepEveryCharacter() {
        assertEquals(JsonValue.Text("\"\\/\b\u000C\n\r\t\u202E\u0000"), one(""""\"\\\/\b\f\n\r\t\u202E\u0000""""))
        assertEquals(JsonValue.Text("\uD83D\uDE00"), one(""""\ud83d\uDE00""""))
        assertEquals(JsonValue.Text("bl\u00E5 \uD83D\uDE00"), one("\"bl\u00E5 \uD83D\uDE00\""))
    }

    @Test
    fun aNameTwiceIsRefused() = refused("a name occurs twice",
        """{"argv":["ls"],"argv":["rm"]}""", """{"o":{"x":1,"x":1}}""", """{"argv":1,"\u0061rgv":2}""")

    @Test
    fun onlyIntegersBelow2To53() {
        assertEquals(JsonValue.Number(9007199254740991), one("9007199254740991"))
        assertEquals(JsonValue.Number(0), one("0"))
        refused("not an integer", """{"a":1.0}""", """{"a":1e0}""", """{"a":1E2}""")
        refused("2^53", """{"a":9007199254740992}""", """{"a":99999999999999999999}""")
        refused("not a number", """{"a":01}""", """{"a":00}""")
        refused("not a value", """{"a":+1}""", """{"a":-1}""", """{"a":-0}""", """{"a":-}""", """{"a":.5}""", """{"a":NaN}""")
    }

    @Test
    fun nullIsRefused() = refused("not a value", """{"files":null}""", """{"a":[null]}""")

    @Test
    fun anUnpairedSurrogateIsRefused() = refused("unpaired surrogate",
        """{"a":"\ud800"}""", """{"a":"\udc00"}""", """{"a":"\ud800\ud800"}""", """{"a":"\ud800x"}""", """{"a":"\ud800\n"}""")

    @Test
    fun brokenBytesAreRefused() {
        fun bytes(vararg b: Int) = "{\"a\":\"".encodeToByteArray() + ByteArray(b.size) { b[it].toByte() } + "\"}".encodeToByteArray()
        // A stray byte, a cut sequence, an overlong slash, a surrogate as bytes, above U+10FFFF.
        listOf(bytes(0xFF), bytes(0xC3), bytes(0xC0, 0xAF), bytes(0xED, 0xA0, 0x80), bytes(0xF4, 0x90, 0x80, 0x80)).forEach {
            assertEquals("not UTF-8", assertFailsWith<MalformedMessage> { parseStrictJson(it) }.message)
        }
    }

    @Test
    fun onlyOneObjectAndNothingElse() {
        refused("not an object", "", " ", "[]", "1", "\"a\"", "\uFEFF{}", "\u00A0{}")
        refused("something after", "{}{}", "{} x", "{}\u0000", "{},")
        refused("cut off", "{", "{\"a", "{\"a\":[1", "{\"a\":\"\\u12")
        refused("is missing", "{a:1}", "{'a':1}", "{\"a\" 1}", "{\"a\":1,}", "{\"a\":1 \"b\":2}")
        refused("not a value", "{\"a\":}", "{\"a\":[1,]}", "{\"a\":True}", "{\"a\":tru}")
        refused("control character", "{\"a\":\"\n\"}", "{\"a\":\"\u0000\"}")
        refused("unknown escape", """{"a":"\x41"}""", """{"a":"\'"}""")
        refused("hex digit", """{"a":"\u00g0"}""", """{"a":"\u+123"}""")
    }

    @Test
    fun nestingHasALimit() {
        parse("{\"a\":" + "[".repeat(7) + "]".repeat(7) + "}")
        refused("too deep", "{\"a\":" + "[".repeat(8) + "]".repeat(8) + "}", "{\"a\":" + "[".repeat(100_000))
    }

    @Test
    fun exactlyTheNamedFields() {
        val o = parse("""{"v":1,"type":"x"}""")
        assertEquals(setOf("v", "type"), o.exactly(setOf("v", "type")).keys)
        assertEquals("\"files\" is missing", assertFailsWith<MalformedMessage> { o.exactly(setOf("v", "type", "files")) }.message)
        assertEquals("an unknown name", assertFailsWith<MalformedMessage> { o.exactly(setOf("v")) }.message)
        assertFailsWith<MalformedMessage>("another case is another name") { parse("""{"V":1}""").exactly(setOf("v")) }
    }

    @Test
    fun aRefusalNeverRepeatsTheText() {
        val e = assertFailsWith<MalformedMessage> { parse("""{"secret-name":"secret-text\q"}""") }
        assertTrue("secret" !in e.message!!, e.message)
    }
}
