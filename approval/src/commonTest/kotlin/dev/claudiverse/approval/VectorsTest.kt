package dev.claudiverse.approval

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The protocol's own vectors, made by the machine's side. */
class VectorsTest {

    private val all = parseStrictJson(testdata("vectors.json"))
    private fun JsonValue.at(name: String) = (this as JsonValue.Fields).values.getValue(name)
    private fun JsonValue.text(name: String) = (at(name) as JsonValue.Text).value
    private fun JsonValue.list(name: String) = (at(name) as JsonValue.Items).values
    private fun JsonValue.has(name: String) = name in (this as JsonValue.Fields).values
    private fun JsonValue.texts(name: String) = list(name).map { (it as JsonValue.Text).value }
    private fun JsonValue.valid() = (at("valid") as JsonValue.Bool).value

    private val keys = (all.at("keys") as JsonValue.Fields).values.mapValues { (_, k) ->
        PublicKey.parse(k.text("public_spki")).also { assertEquals(k.text("key_id"), it.id) }
    }
    private val host = keys.getValue("host")
    private val pinned = { id: String -> host.takeIf { it.id == id } }

    /** The receiver of a result has paired two machines. */
    private val bothPinned = { id: String -> listOf(host, keys.getValue("second_host")).firstOrNull { it.id == id } }

    private fun shown(runs: List<Run>) = runs.joinToString("") { it.text }

    @Test
    fun strings() {
        val cases = all.list("display")
        assertEquals(25, cases.size)
        cases.forEach { assertEquals(it.text("out"), shown(displayQuoted(it.text("in")))) }
    }

    @Test
    fun scripts() {
        val cases = all.list("display_script")
        assertEquals(22, cases.size)
        cases.forEach { assertEquals(it.texts("out"), displayScript(it.text("in")).map(::shown)) }
    }

    /** Which of our answers fits the reason the vectors give: refused is not enough, it must be for that reason. */
    private fun assertRefused(c: JsonValue, got: Opened<*>, texts: Map<String, String>) {
        val name = c.text("name")
        when (val why = c.text("why")) {
            "the signature does not cover this payload", "wrong key", "domain separation", "signatures are DER", "no signature" ->
                assertEquals<Opened<*>>(Opened.BadSignature, got, name)
            "the key id is not the pinned one" -> assertEquals<Opened<*>>(Opened.UnknownKey, got, name)
            else -> {
                val text = when (got) {
                    is Opened.Malformed -> got.why
                    is Opened.NotAllowed -> got.why
                    else -> error("$name: $got")
                }
                val expected = texts[name] ?: texts[why] ?: error("no reason for $name: $text")
                assertTrue(expected in text, "$name ($why) was refused because: $text")
                val signed = name !in ENVELOPE_ONLY
                assertEquals(signed, got is Opened.NotAllowed, name)
            }
        }
    }

    @Test
    fun requests() {
        val cases = all.list("requests")
        assertEquals(94, cases.size)
        var argv = 0
        var scripts = 0
        for (c in cases) {
            val got = openRequest(c.text("envelope").encodeToByteArray(), pinned)
            if (!c.valid()) { assertRefused(c, got, REASONS); continue }
            val r = assertIs<Opened.Valid<Request>>(got, "${c.text("name")}: $got").message
            assertEquals(c.text("request_sha256"), r.hash)
            assertEquals(host.id, r.hostKeyId)
            // Not every vector spells out what is shown; the counts below say how many do.
            if (c.has("display_argv")) { argv++; assertEquals(c.texts("display_argv"), r.argv.map { shown(displayQuoted(it)) }) }
            if (c.has("display_why")) assertEquals(c.text("display_why"), shown(displayQuoted(r.why)))
            if (c.has("display_script")) { scripts++; assertEquals(c.texts("display_script"), displayScript(r.script!!.text).map(::shown)) }
        }
        assertEquals(11 to 8, argv to scripts)
    }

    @Test
    fun everyFieldOfARequestIsRead() {
        fun open(name: String) = assertIs<Opened.Valid<Request>>(
            openRequest(all.list("requests").first { it.text("name") == name }.text("envelope").encodeToByteArray(), pinned),
        ).message
        val r = open("argument that can be changed after the approval")
        assertEquals(listOf("cp", "/home/me/a", "/etc/a"), r.argv)
        assertEquals(listOf(Changeable(1, "/home/me/a")), r.changeable)
        assertEquals(listOf("example-host", "/usr/bin/cp", "/", "The service hangs.", "example-seat"), listOf(r.host, r.exe, r.cwd, r.why, r.seat))
        assertEquals(Caller(1000, 4242, "cv-admin"), r.caller)
        assertEquals(600, r.timeoutS)
        assertEquals(1_800_000_000L to 1_800_000_600L, r.created to r.expires)
        assertEquals(false, r.noOutput)
        assertEquals(null, r.script)
        val s = open("script")
        assertTrue(s.script!!.path in s.argv && s.script.text.startsWith("#!"))
    }

    @Test
    fun results() {
        val cases = all.list("results")
        assertEquals(32, cases.size)
        for (c in cases) {
            val got = openResult(c.text("envelope").encodeToByteArray(), bothPinned)
            if (c.text("name") == ANOTHER_MACHINE) {
                // Rightly signed by a paired machine: only the request it names shows what is wrong.
                val r = assertIs<Opened.Valid<Result>>(got).message
                val here = Remembered(host.id, Decision.Approve)
                assertEquals(Alarm.WrongMachine, alarmAbout(r, KeyIds(setOf(r.deviceKeyId!!), emptySet()), KeyIds(emptySet(), emptySet())) { here })
                continue
            }
            if (!c.valid()) { assertRefused(c, got, REASONS); continue }
            val r = assertIs<Opened.Valid<Result>>(got, "${c.text("name")}: $got").message
            assertEquals(c.text("request_sha256"), r.requestHash)
            assertEquals(c.text("state"), r.state.text)
            assertEquals(if (c.has("decision")) c.text("decision") else "", r.decision?.text ?: "")
            assertEquals((c.at("exit_code") as JsonValue.Number).value.toInt(), r.exitCode ?: 256)
            assertEquals(r.decision != null, r.deviceKeyId != null)
            assertEquals(r.state == State.Ran, r.started != null)
        }
    }

    /** From the same request we make the very answer the machine takes, and its signature fits ours. */
    @Test
    fun answers() {
        var made = 0
        for (c in all.list("answers").filter { it.valid() }) {
            val envelope = c.text("envelope")
            val fields = parseStrictJson(envelope.encodeToByteArray())
            val key = keys.values.first { it.id == fields.text("key_id") }
            val pending = c.at("pending")
            val indexes = pending.list("changeable").map { v -> ((v as? JsonValue.Number) ?: v.at("index") as JsonValue.Number).value.toInt() }
            val request = requestWith(pending.text("request_sha256"), indexes)
            val answer = if (c.text("decision") == "approve") approve(request, indexes.toSet(), key) else refuse(request, key)
            assertContentEquals("cv-admin/v1/answer\u0000${c.text("payload")}".encodeToByteArray(), answer.toSign, c.text("name"))
            assertEquals(envelope, answer.seal(Base64.decode(fields.text("signature"))).decodeToString())
            made++
        }
        assertEquals(5, made)
    }

    private companion object {
        const val ANOTHER_MACHINE = "another paired machine reports on this request"

        /** Refused before a signature could count. */
        val ENVELOPE_ONLY = setOf(
            "envelope version 2", "unknown name in the envelope", "name twice in the envelope", "text after the envelope", "cut off",
            "line break in the base64", "base64 without its padding", "base64 with stray bits before the padding",
            "byte order mark before the envelope", "payload of 98305 bytes",
        )

        /** By the vector's name or its reason: a part of ours. */
        val REASONS = mapOf(
            "envelope version 2" to "an unknown version",
            "payload version 2" to "not a version 1",
            "unknown names are refused" to "an unknown name",
            "repeated names are refused" to "a name occurs twice",
            "trailing data" to "something after the object",
            "not JSON" to "cut off",
            "one spelling of base64" to "is not base64",
            "type must be request" to "not a version 1 request",
            "type must be result" to "\"request_sha256\" is missing",
            "invalid UTF-8" to "not UTF-8",
            "no byte order mark" to "not an object",
            "host_key_id must be the pinned key" to "names another machine's key",
            "a name is missing" to "is missing",
            "names are exact" to "is missing",
            "null is refused everywhere" to "not a value the protocol has",
            "an escape that is half a character is an error, not U+FFFD" to "an unpaired surrogate",
            "number 600.0" to "not an integer",
            "number 6e2" to "not an integer",
            "number 0600" to "not a number",
            "number -0" to "not a value the protocol has",
            "started is -0" to "not a value the protocol has",
            "integers are below 2^53" to "2^53",
            "expires - created is over 600" to "not open for 1 to 600",
            "expires must be after created" to "not open for 1 to 600",
            "argv is empty" to "not 1 to 256 arguments",
            "at most 256" to "not 1 to 256 arguments",
            "at most 32768 together" to "the arguments are too long",
            "sha256 must be that of text" to "not the one that was hashed",
            "path must be one of argv" to "not in the command",
            "changeable argument -1 of 1 to 2" to "not a value the protocol has",
            "index must be from 1 to the last of argv" to "that is not there",
            "indexes rise" to "not in order",
            "timeout_s is 1 to 600" to "the time limit",
            "uid is 0 to 4294967295" to "no such user or process",
            "pid is 0 to 2147483647" to "no such user or process",
            "created must be above 0" to "not open for 1 to 600",
            "exe must not be empty" to "\"exe\" is not",
            "cwd must not be empty" to "\"cwd\" is not",
            "exe begins with /" to "not an absolute path",
            "cwd begins with /" to "not an absolute path",
            "changeable without a path" to "\"path\" is not",
            "changeable path of 4097 bytes" to "\"path\" is not",
            "at most 32768" to "\"text\" is not",
            "a script begins with a #! line, so it is never empty" to "\"text\" is not",
            "why is 1 to 1000 bytes" to "\"why\" is not",
            "seat of 101 bytes" to "\"seat\" is not",
            "host of 101 bytes" to "\"host\" is not",
            "at most 64" to "\"process\" is not",
            "cwd of 4097 bytes" to "\"cwd\" is not",
            "exe of 4097 bytes" to "\"exe\" is not",
            "no command can get it" to "a NUL character",
            "payload of 98305 bytes" to "the payload is too large",
            "states are fixed" to "an unknown state",
            "64 hex digits" to "is not a SHA-256",
            "started must be set when it ran" to "it ran, but",
            "0 to 255 when it ran" to "it ran, but",
            "exit_code must be 256 unless it ran" to "it did not run, but",
            "decision must fit the state" to "the decision does not fit",
            "ran without a device" to "is not a SHA-256",
            "expired with a device" to "a device although nobody decided",
            "ended must be set" to "no end",
        )
    }
}

internal fun requestWith(hash: String, changeable: List<Int> = emptyList()) = Request(
    hash = hash, hostKeyId = "", host = "", exe = "/bin/x", argv = List(9) { "x" }, cwd = "/", script = null,
    changeable = changeable.map { Changeable(it, "/x") }, why = "x", seat = "", caller = Caller(0, 1, ""),
    timeoutS = 1, noOutput = false, created = 1, expires = 2,
)
