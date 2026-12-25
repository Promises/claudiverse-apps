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
        val r = api.adminRequests().single()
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
        assertEquals(AnswerDelivery.Said("accepted"), a.deliver(3, hash, envelope))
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
        assertEquals(AnswerDelivery.Said("not_pending"), a.deliver(3, hash, envelope))
        assertEquals(4, calls.size)
        assertEquals(1, calls.toSet().size)
    }

    @Test
    fun aSilentMachineIsNotAYes() = runTest {
        val (_, a) = approvals { json("""{"code":"unknown"}""") }
        assertEquals(AnswerDelivery.NotConfirmed, a.deliver(3, hash, envelope))
        assertEquals(4, calls.size)
    }

    @Test
    fun whatTheServerWillNotTakeIsNotSentAgain() = runTest {
        for (status in listOf(HttpStatusCode.NotFound, HttpStatusCode.PayloadTooLarge, HttpStatusCode.Forbidden)) {
            calls.clear()
            val (_, a) = approvals { json("""{"error":"no"}""", status) }
            assertEquals(status.value, assertFailsWith<ApiException> { a.deliver(3, hash, envelope) }.httpStatus)
            assertEquals(1, calls.size)
        }
    }

    @Test
    fun resultsAreReadToTheEnd() = runTest {
        val (_, a) = approvals { r ->
            when (r.url.parameters["after"]) {
                "5" -> json("""{"results":[${result(6)},${result(9)}],"next_after":9,"more":true}""")
                "9" -> json("""{"results":[${result(12)}],"next_after":12,"more":false}""")
                else -> error("asked for ${r.url}")
            }
        }
        val pages = ArrayList<Pair<List<Long>, Long>>()
        assertEquals(12, a.newResults(5) { p -> pages += p.results.map { it.id } to p.nextAfter })
        assertEquals(listOf(listOf(6L, 9L) to 9L, listOf(12L) to 12L), pages)
    }

    /** next_after is only the server's word: it must not skip results that were not sent, nor go round for ever. */
    @Test
    fun aWrongNextAfterIsNotFollowed() = runTest {
        val (_, far) = approvals { json("""{"results":[${result(6)}],"next_after":999999,"more":false}""") }
        assertEquals(6, far.newResults(5) { assertEquals(6, it.nextAfter) })
        calls.clear()
        val (_, round) = approvals { json("""{"results":[],"next_after":5,"more":true}""") }
        assertEquals(5, round.newResults(5) { error("nothing to store") })
        val (_, back) = approvals { json("""{"results":[${result(2)}],"next_after":2,"more":true}""") }
        assertEquals(5, back.newResults(5) { })
        assertEquals(2, calls.size)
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

    /** The page hangs on something that looks like a seat; a real seat cannot hide by taking its title. */
    @Test
    fun thePageIsNoSeat() = runTest {
        fun seat(id: Int, title: String, type: String) = """{"id":$id,"title":"$title","status":"active","type":"$type"}"""
        val (api, _) = approvals {
            json("""{"sessions":[${seat(1, "admin-approvals", "spawned")},${seat(2, "admin-approvals", "sidecar")},${seat(3, "lorem-worker", "spawned")}]}""")
        }
        assertEquals(listOf(2L, 3L), api.seats().map { it.id })
        fun page(title: String) = HumanRequest(1, 1, title, "A machine asks for an approval", null, null, null)
        assertTrue(page("admin-approvals").isAdminApprovals)
        assertFalse(page("lorem-worker").isAdminApprovals)
    }
}
