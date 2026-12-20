package dev.claudiverse.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The operator's pause of fleets and seats, as the web panel shows it (web/src/lib/pause.ts). */
class PauseTest {

    private val utc = TimeZone.UTC
    private val now = parseServerTime("2026-12-20T15:00:00Z")!!

    private fun seat(json: String) = Seat.from(Json.parseToJsonElement(json).jsonObject)

    @Test
    fun aSeatsBadgeSaysWhyAndSinceWhen() {
        val own = seat("""{"id":1,"title":"lorem","status":"running","paused":true,"paused_reason":"seat","paused_since":"2026-12-20T14:02:00Z"}""")
        assertEquals("Paused since 14:02", pauseLabel(own, now, utc))
        assertTrue(own.canTogglePause)
        val byFleet = seat("""{"id":2,"title":"ipsum","status":"running","paused":true,"paused_reason":"fleet","paused_fleet":"dolor","paused_since":"2026-12-19T09:05:00Z"}""")
        assertEquals("Paused (fleet dolor) since 19 Dec 09:05", pauseLabel(byFleet, now, utc))
        val free = seat("""{"id":3,"title":"sit","status":"running"}""")
        assertNull(pauseLabel(free, now, utc))
        assertTrue(free.canTogglePause)
    }

    @Test
    fun aSeatPausedOnlyThroughItsFleetHasNoResumeOfItsOwn() {
        val byFleet = seat("""{"id":2,"title":"ipsum","status":"running","paused":true,"paused_reason":"fleet","paused_fleet":"dolor"}""")
        assertTrue(byFleet.pausedByFleetOnly)
        assertFalse(byFleet.canTogglePause)
    }

    @Test
    fun pausingAFleetAsksFirstCountingItsSeats() {
        val f = Fleet.from(Json.parseToJsonElement("""{"fleet":"dolor","paused":false,"runners":[],
            "seats":[{"id":1,"title":"a"},{"id":2,"title":"b"},{"id":3,"title":"c"}]}""").jsonObject)
        assertEquals("Pause 3 seats in dolor? Running turns are interrupted.", fleetPauseConfirm(f))
        assertEquals("Pause 1 seat in dolor? Running turns are interrupted.", fleetPauseConfirm(f.copy(seats = f.seats.take(1))))
        val paused = Fleet.from(Json.parseToJsonElement("""{"fleet":"dolor","paused":true,"paused_since":"2026-12-20T14:30:00Z","paused_by":"app","seats":[]}""").jsonObject)
        assertEquals("Paused since 14:30", pauseLabel(paused, now, utc))
        assertEquals("app", paused.pausedBy)
    }

    private fun api(body: String) =
        Api({ ServerAccess("http://server.example:4010", "tok") }, HttpClient(MockEngine { respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json")) }))

    @Test
    fun aSendToAPausedSeatIsHeldAndSaidSo() = runTest {
        val r = api("""{"status":"held","paused":true,"paused_reason":"fleet","paused_since":"2026-12-20T14:30:00Z","reason":"lorem is paused by the operator (fleet dolor); it gets this when it resumes"}""")
            .send(1, "hello")
        assertTrue(r.accepted, "taken: never sent again")
        assertTrue(r.paused)
        assertEquals("Held: lorem is paused by the operator (fleet dolor); it gets this when it resumes", heldNotice(r.reason))
        val busy = api("""{"status":"held","message_id":"m1"}""").send(1, "hello")
        assertFalse(busy.paused, "an ordinary 15 s hold for a busy seat is not a pause")
    }

    @Test
    fun theFleetsAnswerIsRead() = runTest {
        val p = api("""{"fleet":"dolor","paused":true,"paused_since":"2026-12-20T14:30:00Z","paused_by":"app"}""").setFleetPaused("dolor", true)
        assertEquals(FleetPause("dolor", true, "2026-12-20T14:30:00Z", "app"), p)
    }
}
