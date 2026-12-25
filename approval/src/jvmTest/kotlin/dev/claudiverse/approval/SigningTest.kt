package dev.claudiverse.approval

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

/** What needs a private key, with keys made for each run. */
class SigningTest {
    private fun newKey(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    private val machine = newKey()
    private val phone = newKey()
    private fun KeyPair.known() = PublicKey.of(public.encoded)
    private fun KeyPair.sign(bytes: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run { initSign(private); update(bytes); sign() }

    private val trusted = { id: String -> machine.known().takeIf { it.id == id } }

    private fun signed(domain: Domain, payload: String): ByteArray =
        payload.encodeToByteArray().let { envelopeOf(it, machine.known().id, machine.sign(signingInput(domain, it))) }

    private val requestText = """{"v":1,"type":"request","host":"h","host_key_id":"${machine.known().id}","nonce":"${"0".repeat(64)}",""" +
        """"exe":"/bin/cp","argv":["cp","/home/me/a","/etc/a"],"cwd":"/","files":[],"changeable":[{"index":1,"path":"/home/me/a"}],"why":"x",""" +
        """"seat":"","caller":{"uid":0,"pid":1,"process":""},"timeout_s":9,"no_output":false,"created":100,"expires":200}"""
    private val request = assertIs<Opened.Valid<Request>>(openRequest(signed(Domain.Request, requestText), trusted)).message

    private fun resultText(exitCode: Int) = """{"v":1,"type":"result","host_key_id":"${machine.known().id}","request_sha256":"${request.hash}",""" +
        """"state":"ran","decision":"approve","device_key_id":"${phone.known().id}","exit_code":$exitCode,"time_limit":false,"output_cap":false,"started":150,"ended":151}"""

    private fun judged(vararg results: ByteArray) = judge(
        request, Remembered(machine.known().id, Decision.Approve), results.toList(), trusted,
        KeyIds(setOf(phone.known().id), emptySet()), KeyIds(emptySet(), emptySet()), now = 300,
    )

    @Test
    fun fromARequestToASignedAnswer() {
        val answer = approve(request, setOf(1), phone.known())
        val envelope = answer.seal(phone.sign(answer.toSign))
        val opened = openEnvelope(envelope, Domain.Answer, { phone.known() }) { payload, keyId -> payload.decodeToString() to keyId }
        val (payload, keyId) = assertIs<Opened.Valid<Pair<String, String>>>(opened).message
        assertEquals(phone.known().id, keyId)
        assertEquals(
            """{"v":1,"type":"answer","request_sha256":"${request.hash}","decision":"approve","confirmed":[1],"device_key_id":"$keyId"}""", payload,
        )
    }

    @Test
    fun theSameResultSignedTwiceIsOne() {
        val (a, b) = List(2) { signed(Domain.Result, resultText(0)) }
        assertNotEquals(a.decodeToString(), b.decodeToString(), "ECDSA signs with a new random number each time")
        val j = judged(a, b)
        assertEquals(0, assertIs<Standing.Over>(j.standing).result.exitCode)
        assertEquals(emptyList(), j.alarms)
    }

    @Test
    fun anotherExitCodeIsAnotherResult() =
        assertEquals(listOf(Alarm.TwoResults), judged(signed(Domain.Result, resultText(0)), signed(Domain.Result, resultText(1))).alarms)
}
