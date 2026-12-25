package dev.claudiverse.approval

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class EnvelopeTest {

    private val key = PublicKey.parse(Signed.KEY)
    private val trusted = { id: String -> key.takeIf { it.id == id } }
    private val payload = Base64.encode(Signed.PAYLOAD.encodeToByteArray())

    private fun envelope(
        v: String = "1", payload: String = this.payload, keyId: String = Signed.KEY_ID,
        signature: String = Signed.by.getValue(Domain.Request), more: String = "",
    ) = """{"v":$v,"payload":"$payload","key_id":"$keyId","signature":"$signature"$more}"""

    private fun open(s: String, domain: Domain = Domain.Request, keys: (String) -> PublicKey? = trusted) =
        openEnvelope(s.encodeToByteArray(), domain, keys)

    @Test
    fun aGoodOneGivesTheSignedBytes() {
        val o = assertIs<Opened.Verified>(open(envelope()))
        assertContentEquals(Signed.PAYLOAD.encodeToByteArray(), o.payload)
        assertEquals(Signed.KEY_ID, o.keyId)
    }

    @Test
    fun aChangedOneIsAnAlarm() {
        assertEquals(Opened.BadSignature, open(envelope(payload = Base64.encode("""{"hello":"w0rld"}""".encodeToByteArray()))))
        assertEquals(Opened.BadSignature, open(envelope(signature = Signed.WITHOUT_DOMAIN)))
        assertEquals(Opened.BadSignature, open(envelope(signature = "")))
        assertEquals(Opened.BadSignature, open(envelope(), Domain.Answer))
    }

    @Test
    fun anotherKeyIsNotTrusted() {
        assertEquals(Opened.UnknownKey, open(envelope(keyId = PublicKey.parse(Signed.OTHER).id)))
        assertEquals(Opened.UnknownKey, open(envelope()) { null })
        // A lookup that hands out a key of another id must not decide it.
        assertEquals(Opened.UnknownKey, open(envelope()) { PublicKey.parse(Signed.OTHER) })
    }

    @Test
    fun anythingElseIsMalformed() {
        mapOf(
            envelope(v = "2") to "an unknown version",
            envelope(v = "\"1\"") to "an unknown version",
            envelope(v = "true") to "an unknown version",
            envelope(more = ",\"public_key\":\"${Signed.KEY}\"") to "an unknown name",
            envelope(more = ",\"v\":1") to "a name occurs twice",
            envelope().replace("signature", "Signature") to "\"signature\" is missing",
            envelope().replace("\"$payload\"", "{}") to "\"payload\" is not text",
            envelope(payload = "$payload\\n") to "the payload is not base64",
            envelope(payload = payload.trimEnd('=')) to "the payload is not base64",
            envelope(signature = "*") to "the signature is not base64",
            envelope(keyId = Signed.KEY_ID.uppercase()) to "\"key_id\" is not a key id",
            envelope(keyId = Signed.KEY_ID.dropLast(1)) to "\"key_id\" is not a key id",
            "" to "not an object",
        ).forEach { (text, why) ->
            val got = assertIs<Opened.Malformed>(open(text), "accepted: $text").why
            assertEquals(true, got.startsWith(why), "$got, not: $why")
        }
    }

    @Test
    fun theSizesHaveLimits() {
        fun payloadOf(size: Int) = envelope(payload = Base64.encode(ByteArray(size)))
        assertEquals(Opened.BadSignature, open(payloadOf(MAX_PAYLOAD)))
        assertEquals(Opened.Malformed("the payload is too large"), open(payloadOf(MAX_PAYLOAD + 1)))
        assertIs<Opened.Verified>(open(envelope().padEnd(MAX_ENVELOPE)))
        assertEquals(Opened.Malformed("the envelope is too large"), open(envelope().padEnd(MAX_ENVELOPE + 1)))
    }
}
