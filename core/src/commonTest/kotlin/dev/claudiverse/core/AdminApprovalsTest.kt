package dev.claudiverse.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The relay's routes: envelopes as they came, answers sent again unchanged, results read on without gaps or loops. */
class AdminApprovalsTest {
    private val hash = "07d1".repeat(16)

    /** Odd white space and an escape, which any rewriting of the JSON would lose. */
    private val envelope = "{ \"v\":1,\"payload\":\"e\\u0079J2\",\n\"key_id\":\"0c40\",\"signature\":\"ME/+==\" }"
    private fun quoted(s: String) = JsonPrimitive(s).toString()

    private val row = RelayedRequest(7, 3, hash, "open", null, null, null, envelope)

    private val calls = ArrayList<Pair<String, String>>()

    private fun approvals(answer: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): Pair<Api, AdminApprovals> {
        val api = Api({ ServerAccess("http://server:4010", "tok") }, HttpClient(MockEngine { r ->
            calls += "${r.method.value} ${r.url.encodedPathAndQuery}" to ((r.body as? TextContent)?.text ?: "")
            check(calls.size < 20) { "it goes round for ever" }
            answer(r)
        }))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        return api to AdminApprovals(api, PhoenixSocket({ ServerAccess("", "") }, scope), scope)
    }

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun request(id: Long, envelope: String) =
        """{"id":$id,"host_id":3,"hash":"$hash","state":"open","received_at":"2026-12-25T10:00:01Z","expires_at":"2026-12-25T10:10:01Z","changed_at":null,"envelope":$envelope}"""

    private fun result(id: Long, envelope: String = quoted(this.envelope)) =
        """{"id":$id,"host_id":3,"request_hash":"$hash","received_at":"2026-12-25T10:01:07Z","envelope":$envelope}"""

    @Test
    fun anEnvelopeIsTheTextThatCame() = runTest {
        val (api, _) = approvals { json("""{"requests":[${request(7, quoted(envelope))}]}""") }
        val r = api.adminRequests().requests.single()
        assertEquals(envelope, r.envelope)
        assertEquals(listOf<Any?>(7L, 3L, hash, "open", "2026-12-25T10:10:01Z", null), listOf(r.id, r.hostId, r.hash, r.state, r.expiresAt, r.changedAt))
        assertEquals("GET /api/admin_requests?state=open&limit=100", calls.single().first)
        api.adminRequests(all = true, before = 7, limit = 50)
        assertEquals("GET /api/admin_requests?state=all&before=7&limit=50", calls.last().first)
    }

    /** An object would have to be written out again, and that is not what was signed. The row stays, to raise the alarm. */
    @Test
    fun anEnvelopeThatIsNotTextIsNoneButTheRowStays() = runTest {
        val (api, _) = approvals { json("""{"results":[${result(1, "{\"v\":1}")},${result(2, "null")},${result(3, "5")}],"next_after":3,"more":false}""") }
        assertEquals(listOf("", "", ""), api.adminResults(0).results.map { it.envelope })
    }

    @Test
    fun anAnswerIsSentAsText() = runTest {
        val (_, a) = approvals { json("""{"code":"accepted"}""") }
        assertEquals(AnswerDelivery.Said("accepted"), a.deliver(row, hash, envelope))
        val (call, body) = calls.single()
        assertEquals("POST /api/admin_hosts/3/requests/$hash/answer", call)
        assertEquals(JsonPrimitive(envelope), Json.parseToJsonElement(body).jsonObject["answer"])
    }

    /** The very same bytes again: a new signature would take a second fingerprint. */
    @Test
    fun anAnswerNobodyConfirmedIsSentAgainUnchanged() = runTest {
        var n = 0
        val (_, a) = approvals {
            when (++n) {
                1 -> json("""{"code":"unknown"}""")
                2 -> throw IOException("connection lost")
                3 -> json("{}", HttpStatusCode.BadGateway)
                else -> json("""{"code":"not_pending"}""")
            }
        }
        assertEquals(AnswerDelivery.Said("not_pending"), a.deliver(row, hash, envelope))
        assertEquals(4, calls.size)
        assertEquals(1, calls.toSet().size)
    }

    @Test
    fun aSilentMachineIsNotAYes() = runTest {
        val (_, a) = approvals { json("""{"code":"unknown"}""") }
        assertEquals(AnswerDelivery.NotConfirmed, a.deliver(row, hash, envelope))
        assertEquals(4, calls.size)
    }

    @Test
    fun whatTheServerWillNotTakeIsNotSentAgain() = runTest {
        for (status in listOf(HttpStatusCode.NotFound, HttpStatusCode.PayloadTooLarge, HttpStatusCode.Forbidden)) {
            calls.clear()
            val (_, a) = approvals { json("""{"error":"no"}""", status) }
            assertEquals(status.value, assertFailsWith<ApiException> { a.deliver(row, hash, envelope) }.httpStatus)
            assertEquals(1, calls.size)
        }
    }

    /** The server lists what we checked under another name: it would send the answer to something else. */
    @Test
    fun aRequestListedUnderAnotherHashIsNotAnswered() = runTest {
        val (_, a) = approvals { json("""{"code":"accepted"}""") }
        assertEquals(AnswerDelivery.WrongHash, a.deliver(row.copy(hash = "00".repeat(32)), hash, envelope))
        assertEquals(0, calls.size)
    }

    @Test
    fun aServerThatIsBusyIsAskedAgain() = runTest {
        for (status in listOf(HttpStatusCode.RequestTimeout, HttpStatusCode.TooManyRequests)) {
            var n = 0
            val (_, a) = approvals { if (++n == 1) json("{}", status) else json("""{"code":"accepted"}""") }
            assertEquals(AnswerDelivery.Said("accepted"), a.deliver(row, hash, envelope))
        }
    }

    /** A server that lists as the relay does: what comes after an id, oldest first, two at a time. */
    private fun listing(ids: () -> List<Long>) = approvals { r ->
        val after = r.url.parameters["after"]!!.toLong()
        val rest = ids().sorted().filter { it > after }
        json("""{"results":[${rest.take(2).joinToString(",") { result(it) }}],"next_after":${rest.take(2).lastOrNull() ?: after},"more":${rest.size > 2}}""")
    }

    private suspend fun AdminApprovals.read(fromStart: Boolean = false): List<Long> =
        ArrayList<Long>().also { got -> readResults(fromStart) { page -> got += page.map { it.id } } }

    @Test
    fun resultsAreReadToTheEndAndThenOnlyNewOnes() = runTest {
        val ids = mutableListOf(3L, 6, 9, 12, 13)
        val (_, a) = listing { ids }
        assertEquals(listOf(3L, 6, 9, 12, 13), a.read())
        assertEquals(emptyList(), a.read())
        ids += 14
        assertEquals(listOf(14L), a.read())
        assertEquals(6, a.read(fromStart = true).size)
    }

    /** Found in review: with the position kept for good, either of these hid every later result. */
    @Test
    fun aWrongIdOrARestoredDatabaseHidesNothingForGood() = runTest {
        val ids = mutableListOf(1L, 2, Long.MAX_VALUE - 1)
        val (_, a) = listing { ids }
        a.read()
        ids -= Long.MAX_VALUE - 1
        ids += listOf(3L, 4L)
        assertEquals(listOf(1L, 2, 3, 4), a.read(fromStart = true))
        ids.clear()
        ids += listOf(1L, 2)
        assertEquals(listOf(1L, 2), a.read(fromStart = true))
        ids += 3
        assertEquals(listOf(3L), a.read())
    }

    /** Found in review: the Mac keeps one client across sign-out and sign-in, and ids start again on another server. */
    @Test
    fun anotherServerIsReadFromItsStart() = runTest {
        var ids = listOf(48L, 49, 50)
        val (_, a) = listing { ids }
        assertEquals(3, a.read().size)
        a.stop()
        ids = listOf(1L, 2, 3)
        assertEquals(listOf(1L, 2, 3), a.read())
        // Stopped while a page is stored: the rest is not given, and nothing is remembered of it.
        val got = ArrayList<Long>()
        a.readResults(fromStart = true) { page -> got += page.map { it.id }; a.stop() }
        assertEquals(listOf(1L, 2), got)
        assertEquals(listOf(1L, 2, 3), a.read())
    }

    @Test
    fun aPageAskedForBeforeStopIsNotStored() = runTest {
        lateinit var a: AdminApprovals
        a = approvals { a.stop(); json("""{"results":[${result(6)}],"more":false}""") }.second
        assertEquals(emptyList(), a.read())
    }

    /** What could not be stored comes again. */
    @Test
    fun aPageThatWasNotStoredIsNotPassedOver() = runTest {
        val (_, a) = listing { listOf(1L, 2, 3) }
        assertFailsWith<IllegalStateException> { a.readResults { page -> check(3L !in page.map { it.id }) } }
        assertEquals(listOf(3L), a.read())
    }

    @Test
    fun aServerThatNeverEndsIsLeft() = runTest {
        val (_, round) = approvals { json("""{"results":[],"next_after":5,"more":true}""") }
        assertEquals(emptyList(), round.read())
        val (_, back) = approvals { json("""{"results":[${result(2)}],"next_after":1,"more":true}""") }
        assertEquals(listOf(2L), back.read())
    }

    @Test
    fun aRowThatCannotBeReadTakesNoOthersWithIt() = runTest {
        val (api, _) = approvals { r ->
            if ("results" in r.url.encodedPath) json("""{"results":[{"id":1},${result(2)}],"more":false}""")
            else json("""{"requests":[{"host_id":3},${request(7, quoted(envelope))}]}""")
        }
        assertEquals(listOf(2L), api.adminResults(0).results.map { it.id })
        assertEquals(listOf(7L), api.adminRequests().requests.map { it.id })
    }

    /** Found while reviewing the Mac: a page with a bad row looked like the last one, and the history ended there. */
    @Test
    fun aRowThatCannotBeReadDoesNotEndTheHistory() = runTest {
        val (api, _) = approvals { r ->
            val before = r.url.parameters["before"]?.toLong() ?: 100
            val rows = (9L downTo 1).filter { it < before }.take(3)
            json("""{"requests":[${rows.joinToString(",") { if (it in 4..7) "{\"id\":$it}" else request(it, quoted(envelope)) }}]}""")
        }
        val seen = ArrayList<Long>()
        var before: Long? = null
        do {
            val page = api.adminRequests(all = true, before = before, limit = 3)
            seen += page.requests.map { it.id }
            before = page.older
        } while (before != null)
        // The whole second page was unreadable.
        assertEquals(listOf(9L, 8, 3, 2, 1), seen)
        // The last page was full, so one more was asked for, and it was empty.
        assertEquals(4, calls.size)
        // A server that gives the same page again is not followed.
        val (stuck, _) = approvals { json("""{"requests":[${request(5, quoted(envelope))}]}""") }
        assertEquals(5L, stuck.adminRequests(limit = 1).older)
        assertEquals(null, stuck.adminRequests(before = 5, limit = 1).older)
    }

    /** They hold commands and scripts: gone when nothing watches any more, also when a reply comes late. */
    @Test
    fun nothingIsLeftAfterStop() = runTest {
        lateinit var a: AdminApprovals
        var stopMeanwhile = false
        a = approvals {
            if (stopMeanwhile) a.stop()
            json("""{"requests":[${request(1, quoted(envelope))}]}""")
        }.second
        a.refresh()
        assertEquals(1 to ApprovalsRead.Read, a.open.value.size to a.read.value)
        a.stop()
        // Empty, but not "nothing waits".
        assertEquals(0 to ApprovalsRead.NotYet, a.open.value.size to a.read.value)
        stopMeanwhile = true
        a.refresh()
        assertEquals(0 to ApprovalsRead.NotYet, a.open.value.size to a.read.value)
    }

    @Test
    fun anEventReadsTheListAgain() = runTest {
        var n = 0L
        val (_, a) = approvals { json("""{"requests":[${request(++n, quoted(envelope))}]}""") }
        a.onEvent("admin_changed")
        assertEquals(1L, a.open.value.single().id)
        a.onEvent("seat_restart")
        assertEquals(1, calls.size)
        a.onEvent("admin_changed")
        assertEquals(2L to 2L, a.open.value.single().id to a.changes.value)
    }

    @Test
    fun anOlderServerHasNone() = runTest {
        var status = HttpStatusCode.OK
        val (_, a) = approvals { json("""{"requests":[${request(1, quoted(envelope))}]}""", status) }
        a.refresh()
        // One failed read does not empty the list.
        status = HttpStatusCode.BadGateway
        a.refresh()
        assertTrue(a.supported.value && a.open.value.size == 1)
        assertEquals(ApprovalsRead.Failed, a.read.value)
        status = HttpStatusCode.NotFound
        a.refresh()
        assertFalse(a.supported.value || a.open.value.isNotEmpty())
    }

    @Test
    fun machinesKeysAndTheBlock() = runTest {
        val (api, _) = approvals { r ->
            when {
                r.url.encodedPath.endsWith("/block") -> json("""{"id":3,"blocked_until":"2026-12-25T11:00:00Z"}""")
                else -> json(
                    """{"hosts":[{"id":3,"name":"example-host","online":true,"public_key":"MFkw","key_changed_at":"2026-12-01T08:00:00Z","seen_at":null,"blocked_until":null}],""" +
                        """"devices":[{"name":"phone","public_key":"MFkw","offered_at":"2026-12-01T08:02:00Z"}]}""",
                )
            }
        }
        assertEquals(
            AdminHosts(
                listOf(AdminHost(3, "example-host", true, "MFkw", "2026-12-01T08:00:00Z", null, null)),
                listOf(OfferedDeviceKey("phone", "MFkw", "2026-12-01T08:02:00Z")),
            ),
            api.adminHosts(),
        )
        assertEquals(1, api.offerDeviceKey("MFkw", "phone").size)
        assertEquals("POST /api/admin_hosts" to """{"device_public_key":"MFkw","name":"phone"}""", calls.last())
        assertEquals("2026-12-25T11:00:00Z", api.blockAdminHost(3, 60))
        assertEquals("POST /api/admin_hosts/3/block" to """{"minutes":60}""", calls.last())
    }

    /** Known by the kind alone, which only the server sets: a perfect imitation is still a seat. */
    @Test
    fun thePageIsKnownByItsKindAlone() = runTest {
        fun kind(k: String?) = if (k == null) "" else ",\"kind\":$k"
        fun seat(id: Int, title: String, k: String?) = """{"id":$id,"title":"$title","status":"running","type":"spawned"${kind(k)}}"""
        val seats = listOf(
            seat(1, "admin-approvals", "\"admin_approvals\""), seat(2, "admin-approvals", "\"seat\""), seat(3, "admin-approvals", null),
            seat(4, "renamed", "\"admin_approvals\""), seat(5, "lorem-worker", "\"something_new\""), seat(6, "lorem-worker", "null"),
        )
        val (api, _) = approvals { json("""{"sessions":[${seats.joinToString(",")}]}""") }
        assertEquals(listOf(2L, 3, 5, 6), api.seats().map { it.id })
        fun page(k: String?) = HumanRequest.from(
            Json.parseToJsonElement("""{"id":1,"session_id":1,"seat_title":"admin-approvals","summary":"A machine asks for an approval","detail":null${kind(k)}}""").jsonObject,
        ).isAdminApprovals
        assertTrue(page("\"admin_approvals\""))
        for (k in listOf(null, "null", "\"seat\"", "\"security_watch\"", "\"Admin_Approvals\"", "\"something_new\"")) assertFalse(page(k), "$k")
    }

    @Test
    fun theTimeLeftIsRoughAndNeverNegative() {
        val r = row.copy(expiresAt = "2026-12-25T10:10:00Z")
        fun at(time: String) = r.timeLeft(parseServerTime("2026-12-25T10:$time" + "Z")!!)
        assertEquals("about 10 min left", at("00:01"))
        assertEquals("about 1 min left", at("09:00"))
        assertEquals("less than a minute left", at("09:01"))
        assertEquals("its time is over", at("10:00"))
        assertEquals("its time is over", at("59:00"))
        assertEquals("", row.timeLeft(0))
    }
}
