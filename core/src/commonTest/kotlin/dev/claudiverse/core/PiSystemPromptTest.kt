package dev.claudiverse.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A pi seat's system prompt: picked from the .md files on its machine (server 2f06f61), in place of pi's own. */
class PiSystemPromptTest {

    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    private fun host(options: String, prompts: String?) = Host.from(json("""{"name":"ipsum-box","online":true,"spawn":{"options":[$options],
        "runtimes":["claude","pi"],"pi":{"default_model":"zai/glm-5.3","efforts":["high"],"models":[{"id":"zai/glm-5.3","label":"GLM-5.3"}]
        ${prompts?.let { ""","system_prompts":$it""" } ?: ""}}}}"""))

    private val offering = host(""""model","runtime","effort","system_prompt"""", """["lorem-reviewer","terse_v2"]""")

    @Test
    fun thePickerShowsOnlyWhereTheMachineOffersPrompts() {
        assertEquals(listOf("lorem-reviewer", "terse_v2"), piSystemPrompts(offering))
        assertNull(piSystemPrompts(host(""""model","runtime"""", """["lorem-reviewer"]""")), "an agent without the option")
        assertNull(piSystemPrompts(host(""""runtime","system_prompt"""", "[]")), "no prompt files on the machine")
        assertNull(piSystemPrompts(host(""""runtime","system_prompt"""", null)), "a server that sends no list")
        assertNull(piSystemPrompts(Host.from(json("""{"name":"x","spawn":{"options":["system_prompt"],"runtimes":["claude"]}}"""))), "no pi")
    }

    @Test
    fun aPiSpawnSendsOnlyANameTheMachineLists() {
        assertEquals("terse_v2", spawnRequest(offering, "auto", null, null, runtime = PI, systemPrompt = "terse_v2").systemPrompt)
        assertNull(spawnRequest(offering, "auto", null, null, runtime = PI, systemPrompt = "gone").systemPrompt, "a name no longer listed")
        assertNull(spawnRequest(offering, "auto", null, null, runtime = PI).systemPrompt, "none picked: pi's own prompt")
        assertNull(spawnRequest(offering, "auto", null, null, systemPrompt = "terse_v2").systemPrompt, "a Claude seat never")
        val older = host(""""runtime"""", """["terse_v2"]""")
        assertNull(spawnRequest(older, "auto", null, null, runtime = PI, systemPrompt = "terse_v2").systemPrompt, "an agent without the option")
    }

    private val requests = mutableListOf<HttpRequestData>()

    @Test
    fun theSpawnBodyCarriesTheName() = runTest {
        val api = Api({ ServerAccess("http://server", "tok") },
            HttpClient(MockEngine { r -> requests += r; respond("""{"spawn_id":"s1"}""", headers = headersOf(HttpHeaders.ContentType, "application/json")) }))
        api.spawn("ipsum-box", "/work", "pi-1", spawnRequest(offering, "auto", null, null, runtime = PI, systemPrompt = "lorem-reviewer"), null)
        assertEquals("lorem-reviewer", json((requests.last().body as TextContent).text).str("system_prompt"))
        api.spawn("ipsum-box", "/work", "pi-2", spawnRequest(offering, "auto", null, null, runtime = PI), null)
        assertNull(json((requests.last().body as TextContent).text)["system_prompt"], "nothing sent for pi's default")
    }
}
