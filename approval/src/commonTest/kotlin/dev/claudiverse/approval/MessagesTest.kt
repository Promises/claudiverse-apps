package dev.claudiverse.approval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What the vectors do not try: every rule on every field, limits in bytes, and answers that must not be made. */
class MessagesTest {

    private val id = "ab".repeat(32)
    private val script = "#!/bin/sh\necho hei\n"

    private fun request(
        argv: String = """["sh","/run/x"]""", why: String = "x", seat: String = "s", host: String = "h", process: String = "p",
        text: String = script, changeable: String = """[{"index":1,"path":"/run"}]""", created: Long = 100, expires: Long = 200,
    ) = """{"v":1,"type":"request","host":"$host","host_key_id":"$id","nonce":"$id","exe":"/bin/sh","argv":$argv,"cwd":"/",""" +
        """"files":[{"path":"/run/x","sha256":"${sha256Hex(text.encodeToByteArray())}","text":"${text.replace("\n", "\\n")}"}],""" +
        """"changeable":$changeable,"why":"$why","seat":"$seat","caller":{"uid":1,"pid":2,"process":"$process"},""" +
        """"timeout_s":600,"no_output":true,"created":$created,"expires":$expires}"""

    private val result = """{"v":1,"type":"result","host_key_id":"$id","request_sha256":"$id","state":"ran","decision":"approve",""" +
        """"device_key_id":"$id","exit_code":0,"time_limit":false,"output_cap":true,"started":5,"ended":6}"""

    private fun read(s: String) = readRequest(s.encodeToByteArray(), id)
    private fun refused(s: String) = assertFailsWith<MalformedMessage>("accepted: ${s.take(300)}") { read(s) }

    /** Takes every name and every value in turn, and does to it each thing that is not allowed. */
    private fun nothingIsForgiven(message: String, read: (ByteArray) -> Any) {
        read(message.encodeToByteArray())
        var tried = 0
        fun bad(s: String) {
            tried++
            assertFailsWith<MalformedMessage>("accepted: $s") { read(s.encodeToByteArray()) }
        }
        fun write(v: JsonValue): String = when (v) {
            is JsonValue.Text -> "\"" + v.value.replace("\n", "\\n") + "\""
            is JsonValue.Number -> v.value.toString()
            is JsonValue.Bool -> v.value.toString()
            is JsonValue.Items -> v.values.joinToString(",", "[", "]", transform = ::write)
            is JsonValue.Fields -> v.values.entries.joinToString(",", "{", "}") { (k, x) -> "\"$k\":${write(x)}" }
        }
        fun visit(v: JsonValue, put: (String) -> String) {
            val others = listOf("null", "\"zz\"", "7777777", "-1", "-0", "1.0", "1e0", "true", "[]", "{}", "[null]", "[7]", "[{}]")
            for (o in others) {
                // The same type can be a valid value; the vectors and the tests below have those rules.
                val sameType = when (v) {
                    is JsonValue.Text -> o.startsWith("\"")
                    is JsonValue.Number -> o == "7777777"
                    is JsonValue.Bool -> o == "true"
                    is JsonValue.Items -> o == "[]"
                    is JsonValue.Fields -> false
                }
                if (!sameType) bad(put(o))
            }
            if (v is JsonValue.Items) v.values.forEachIndexed { i, x ->
                visit(x) { new -> put(v.values.withIndex().joinToString(",", "[", "]") { (j, y) -> if (i == j) new else write(y) }) }
            }
            if (v is JsonValue.Fields) {
                bad(put(write(v).dropLast(1) + ",\"more\":1}"))
                for ((name, x) in v.values) {
                    fun with(change: (String, String) -> String?) =
                        put(v.values.entries.mapNotNull { (k, y) -> if (k == name) change(k, write(y)) else "\"$k\":${write(y)}" }.joinToString(",", "{", "}"))
                    bad(with { _, _ -> null })
                    bad(with { k, y -> "\"${k.uppercase()}\":$y" })
                    bad(with { k, y -> "\"$k \":$y" })
                    bad(with { k, y -> "\"$k\":$y,\"$k\":$y" })
                    visit(x) { new -> with { k, _ -> "\"$k\":$new" } }
                }
            }
        }
        visit(parseStrictJson(message.encodeToByteArray())) { it }
        assertTrue(tried > 200, "only $tried")
    }

    @Test
    fun nothingIsForgivenInARequest() = nothingIsForgiven(request()) { readRequest(it, id) }

    @Test
    fun nothingIsForgivenInAResult() = nothingIsForgiven(result) { readResult(it, id) }

    /** å is 2 bytes and an emoji 4, however many characters a language counts. */
    @Test
    fun limitsAreBytesOfUtf8() {
        val emoji = "\uD83D\uDE00"
        read(request(why = "å".repeat(500))); refused(request(why = "å".repeat(500) + "a"))
        read(request(why = emoji.repeat(250))); refused(request(why = emoji.repeat(250) + "a"))
        read(request(seat = "å".repeat(50))); refused(request(seat = "å".repeat(51)))
        read(request(host = emoji.repeat(25))); refused(request(host = emoji.repeat(25) + "a"))
        read(request(process = emoji.repeat(16))); refused(request(process = emoji.repeat(16) + "a"))
        read(request(text = "å".repeat(16_384))); refused(request(text = "å".repeat(16_384) + "a"))
        fun argv(filler: String) = """["sh","/run/x","$filler"]"""
        read(request(argv = argv("å".repeat(16_380)))); refused(request(argv = argv("å".repeat(16_380) + "a")))
        // An escape counts as the character it stands for.
        read(request(why = "\\u00e5".repeat(500)))
    }

    @Test
    fun whatTheHostChecksToo() {
        read(request().replace("\"uid\":1,\"pid\":2", "\"uid\":4294967295,\"pid\":2147483647"))
        refused(request().replace("\"files\":[", "\"files\":[{\"path\":\"sh\",\"sha256\":\"${sha256Hex("a".encodeToByteArray())}\",\"text\":\"a\"},"))
        assertFailsWith<MalformedMessage> { readRequest(request().encodeToByteArray(), "cd".repeat(32)) }
        for (flag in listOf("time_limit", "output_cap")) {
            val blocked = result.replace("\"ran\"", "\"blocked\"").replace("\"exit_code\":0", "\"exit_code\":256").replace("\"started\":5", "\"started\":0")
                .replace("\"output_cap\":true", "\"output_cap\":false")
            readResult(blocked.encodeToByteArray(), id)
            assertFailsWith<MalformedMessage>(flag) { readResult(blocked.replace("\"$flag\":false", "\"$flag\":true").encodeToByteArray(), id) }
        }
    }

    @Test
    fun anApprovalNeedsEveryConfirmationAndNoOther() {
        val key = PublicKey.parse(Signed.KEY)
        val r = requestWith(id, listOf(1, 3))
        approve(r, setOf(3, 1), key)
        for (c in listOf(emptySet(), setOf(1), setOf(3), setOf(1, 2), setOf(1, 2, 3))) assertFailsWith<IllegalArgumentException>("$c") { approve(r, c, key) }
        assertFailsWith<IllegalArgumentException> { approve(requestWith(id), setOf(1), key) }
        assertTrue("\"confirmed\":[1,3]" in approve(r, setOf(3, 1), key).toSign.decodeToString())
        assertTrue("\"confirmed\":[]" in refuse(r, key).toSign.decodeToString())
    }

    @Test
    fun anAnswerIsNotSentWithAWrongSignature() {
        val answer = refuse(requestWith(id), PublicKey.parse(Signed.KEY))
        assertFailsWith<IllegalArgumentException> { answer.seal(ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { answer.seal(kotlin.io.encoding.Base64.decode(Signed.by.getValue(Domain.Answer))) }
    }

    @Test
    fun codesAreAClosedList() {
        val codes = listOf(
            "accepted", "not_pending", "changeable_not_confirmed", "bad_signature", "unknown_device", "device_expired",
            "refuse_only", "malformed", "internal",
        )
        assertEquals(codes, AnswerCode.entries.map { it.text })
        codes.forEach { assertEquals(it, AnswerCode.of(it).text) }
        for (other in listOf("", "ok", "ACCEPTED", "accepted ")) assertEquals(AnswerCode.Malformed, AnswerCode.of(other))
    }

    private val mine = "1".repeat(64)
    private val myRefuser = "2".repeat(64)
    private val tablet = "3".repeat(64)
    private val mac = "4".repeat(64)
    private val stranger = "5".repeat(64)
    private val machine = "a".repeat(64)
    private val otherMachine = "b".repeat(64)
    private val approvals = State.entries.filter { it.decision == Decision.Approve }

    private fun alarm(state: State, device: String?, here: Remembered?, from: String = machine): Alarm? = alarmAbout(
        Result("payload", "request", from, state, device, null, false, false, null, 1),
        own = KeyIds(setOf(mine), setOf(myRefuser)), others = KeyIds(setOf(tablet), setOf(mac)),
    ) { hash -> here.takeIf { hash == "request" } }

    @Test
    fun whatWasDecidedHereIsNoAlarm() {
        for (s in approvals) assertEquals(null, alarm(s, mine, Remembered(machine, Decision.Approve)))
        for (k in listOf(mine, myRefuser)) assertEquals(null, alarm(State.Refused, k, Remembered(machine, Decision.Refuse)))
        for (h in listOf(null, Remembered(machine, null), Remembered(machine, Decision.Approve), Remembered(machine, Decision.Refuse))) {
            for (s in approvals) assertEquals(null, alarm(s, tablet, h))
            for (k in listOf(tablet, mac)) assertEquals(null, alarm(State.Refused, k, h))
            for (s in listOf(State.Expired, State.Withdrawn)) assertEquals(null, alarm(s, null, h))
        }
    }

    @Test
    fun aDecisionWithMyKeyThatIDidNotMake() {
        for (h in listOf(null, Remembered(machine, null), Remembered(machine, Decision.Refuse))) {
            for (s in approvals) assertEquals(Alarm.NotApprovedHere, alarm(s, mine, h))
        }
        for (h in listOf(null, Remembered(machine, null), Remembered(machine, Decision.Approve))) {
            for (k in listOf(mine, myRefuser)) assertEquals(Alarm.NotRefusedHere, alarm(State.Refused, k, h))
        }
        assertEquals(listOf(Alarm.FalseResultToo, Alarm.NotRefusedHere), Alarm.entries.filter { !it.loud })
    }

    /** Found in review: another paired machine could say "ran, approved by you" about this one's request. */
    @Test
    fun anotherMachineCannotAnswerForTheOneThatAsked() {
        for (s in State.entries) for (k in listOf(mine, myRefuser, tablet, mac, stranger, null)) for (d in listOf(Decision.Approve, Decision.Refuse, null)) {
            assertEquals(Alarm.WrongMachine, alarm(s, k, Remembered(machine, d), from = otherMachine))
        }
    }

    /** Why a verdict must not be kept: the false result came first, and nothing was wrong with it yet. */
    @Test
    fun aFalseResultBeforeItsRequestIsFoundOutAfterwards() {
        assertEquals(null, alarm(State.Ran, tablet, here = null, from = otherMachine))
        assertEquals(Alarm.WrongMachine, alarm(State.Ran, tablet, Remembered(machine, null), from = otherMachine))
    }

    /** Such a key signs without a fingerprint: it must never pass for an approval, remembered or not. */
    @Test
    fun aRefuseOnlyKeyNeverApproves() {
        for (h in listOf(null, Remembered(machine, null), Remembered(machine, Decision.Approve), Remembered(machine, Decision.Refuse))) {
            for (s in approvals) for (k in listOf(myRefuser, mac)) assertEquals(Alarm.RefuseOnlyKeyApproved, alarm(s, k, h))
        }
    }

    @Test
    fun aKeyNobodyKnows() {
        for (h in listOf(null, Remembered(machine, Decision.Approve))) {
            for (s in approvals + State.Refused) assertEquals(Alarm.UnknownDevice, alarm(s, stranger, h))
        }
    }
}
