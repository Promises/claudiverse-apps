package dev.claudiverse.approval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Real messages of the protocol's vectors, all about its "plain command":
 * what is shown must not depend on the order in which a relay hands them over.
 */
class JudgementTest {
    private val all = parseStrictJson(testdata("vectors.json"))
    private fun JsonValue.at(name: String) = (this as JsonValue.Fields).values.getValue(name)
    private fun JsonValue.text(name: String) = (at(name) as JsonValue.Text).value
    private fun find(list: String, name: String) =
        (all.at(list) as JsonValue.Items).values.first { it.text("name") == name }.text("envelope").encodeToByteArray()

    private val keys = (all.at("keys") as JsonValue.Fields).values.mapValues { (_, k) -> PublicKey.parse(k.text("public_spki")) }
    private val machines = listOf("host", "second_host").map(keys::getValue)
    private val trusted = { id: String -> machines.firstOrNull { it.id == id } }
    private val host = keys.getValue("host").id
    private val request = assertIs<Opened.Valid<Request>>(openRequest(find("requests", "plain command"), trusted)).message

    private val ran = find("results", "ran, too much output")
    private val refused = find("results", "refused")
    private val forged = find("results", "exit code changed, old signature")
    private val otherMachine = find("results", "another paired machine reports on this request")
    private val garbage = ByteArray(0)

    private val approved = Remembered(host, Decision.Approve, accepted = true)
    private val during = request.expires - 1
    private val longAfter = request.expires + 100_000

    private fun judged(vararg results: ByteArray, here: Remembered? = approved, now: Long = longAfter) = judge(
        request, here, results.toList(), trusted,
        own = KeyIds(setOf(keys.getValue("device").id), setOf(keys.getValue("refuser").id)), others = KeyIds(emptySet(), emptySet()), now,
    )

    /** The same in every order; gives the one judgement. */
    private fun inAnyOrder(vararg results: ByteArray, here: Remembered? = approved): Judgement {
        fun orders(l: List<ByteArray>): List<List<ByteArray>> =
            if (l.size < 2) listOf(l) else l.flatMapIndexed { i, x -> orders(l.filterIndexed { j, _ -> j != i }).map { listOf(x) + it } }
        val judgements = orders(results.toList()).map { judged(*it.toTypedArray(), here = here) }
        fun word(s: Standing) = if (s is Standing.Over) "over: ${s.result.payloadHash}" else "$s"
        assertEquals(1, judgements.map { word(it.standing) to it.alarms.toSet() }.toSet().size)
        return judgements.first()
    }

    private fun assertRan(j: Judgement) {
        val r = assertIs<Standing.Over>(j.standing).result
        assertEquals(State.Ran to 3, r.state to r.exitCode)
    }

    @Test
    fun theRealResultEndsIt() {
        val j = judged(ran)
        assertRan(j)
        assertEquals(emptyList(), j.alarms)
        // The same one again is still one. SigningTest has one that was signed anew.
        assertEquals(emptyList(), judged(ran, ran).alarms)
        // It counts at once, whatever the clock says.
        assertRan(judged(ran, now = 0))
    }

    /** Approved, and silence: what happened is not known, for good. */
    @Test
    fun silenceIsNeverDone() {
        val limit = request.expires + request.timeoutS + 60
        for (now in listOf(0, during, request.expires, limit)) assertEquals(Standing.Sent(Decision.Approve, true), judged(now = now).standing)
        for (now in listOf(limit + 1, longAfter, Long.MAX_VALUE)) assertEquals(Standing.NotConfirmed(Decision.Approve), judged(now = now).standing)
        val notTaken = Remembered(host, Decision.Refuse)
        assertEquals(Standing.Sent(Decision.Refuse, false), judged(here = notTaken, now = during).standing)
        assertEquals(Standing.NotConfirmed(Decision.Refuse), judged(here = notTaken).standing)
        assertEquals(emptyList(), judged().alarms)
    }

    @Test
    fun undecidedItIsOpenUntilItIsClearlyOver() {
        for (h in listOf(null, Remembered(host, null))) {
            assertEquals(Standing.Open, judged(here = h, now = during).standing)
            assertEquals(Standing.Open, judged(here = h, now = request.expires + 60).standing)
            assertEquals(Standing.TimeOver, judged(here = h, now = request.expires + 61).standing)
        }
    }

    /** A false result alone changes nothing about the request but raises the alarm, also for one that is still open. */
    @Test
    fun aFalseResultAloneIsAnAlarm() {
        for (f in listOf(forged, garbage, find("results", "unknown host key"), find("results", "unknown state"), find("requests", "plain command"))) {
            assertEquals(Standing.NotConfirmed(Decision.Approve), judged(f).standing)
            assertEquals(listOf(Alarm.FalseResult), judged(f).alarms)
            val open = judged(f, here = null, now = during)
            assertEquals(Standing.Open to listOf(Alarm.FalseResult), open.standing to open.alarms)
        }
    }

    @Test
    fun theRealOneCountsBesideAFalseOne() {
        val j = inAnyOrder(forged, ran, garbage)
        assertRan(j)
        assertEquals(listOf(Alarm.FalseResultToo), j.alarms)
        assertTrue(j.alarms.none { it.loud })
    }

    @Test
    fun twoRealOnesAreBothNotBelieved() {
        val j = inAnyOrder(ran, refused)
        assertEquals(Standing.NotConfirmed(Decision.Approve), j.standing)
        assertTrue(Alarm.TwoResults in j.alarms && Alarm.TwoResults.loud)
        // Also at once, while it could still be running.
        assertEquals(Standing.NotConfirmed(Decision.Approve), judged(ran, refused, now = during).standing)
        assertEquals(Alarm.FalseResultToo, inAnyOrder(ran, refused, forged).alarms.last())
    }

    @Test
    fun anotherMachinesResultLeavesTheRequestAsItWas() {
        val j = judged(otherMachine, now = during)
        assertEquals(Standing.Sent(Decision.Approve, true), j.standing)
        assertEquals(listOf(Alarm.WrongMachine), j.alarms)
        val both = inAnyOrder(otherMachine, ran, forged)
        assertRan(both)
        // The loud one first.
        assertEquals(listOf(Alarm.WrongMachine, Alarm.FalseResultToo), both.alarms)
    }

    /** A real result of the machine, but about another request, that the server lists under this one. */
    @Test
    fun aResultAboutAnotherRequestIsNone() {
        val other = Request(
            "00".repeat(32), request.hostKeyId, "", "/x", listOf("x"), "/", null, emptyList(), "x", "", Caller(0, 1, ""), 1, false, 1, 2,
        )
        val j = judge(other, null, listOf(ran), trusted, KeyIds(emptySet(), emptySet()), KeyIds(emptySet(), emptySet()), now = 1)
        assertEquals(Standing.Open to listOf(Alarm.FalseResult), j.standing to j.alarms)
    }

    @Test
    fun anApprovalNotGivenHereIsAnAlarmBesideTheResult() {
        for (h in listOf(null, Remembered(host, null), Remembered(host, Decision.Refuse))) {
            val j = judged(ran, here = h)
            assertRan(j)
            assertEquals(listOf(Alarm.NotApprovedHere), j.alarms)
        }
    }
}
