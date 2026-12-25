package dev.claudiverse.approval

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Keys and signatures made once with OpenSSL; the private keys were never
 * kept. "Other" is a second key of the same kind.
 */
internal object Signed {
    const val KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEqjTp3eXqkbONviNs49lQdBRHI8IoRw3F+7UgTbGntHXBoc1zbIAsXFIpqqRd/4VCXtc6uP5MwOCNqEF3ENW0jQ=="
    const val KEY_ID = "3a66cabf9047650a1629e4bf737a5e8bc6fe90da48f78ca91ee71e6ef833e6b7"
    const val OTHER = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAETg4Xg0IoQzdxK5Bd+R7hIbk8+OtOHCcfDuC+le1IfI65hXzfBZpvJ5ehSfolwdEEfwHfiRQTbiK0l1nBtmhOYg=="
    const val PAYLOAD = """{"hello":"world"}"""
    val by = mapOf(
        Domain.Request to "MEYCIQDXjvFv6PBMwSMwY9iACvgsvWmrDMiN4CQNLxTCnq+yCAIhAP/Gfd2ZEN9/k88fbe+LXUGSTcf5cVm2zBDhgjOmYsQH",
        Domain.Answer to "MEUCIE/xQx0WahZCmxzgfhAsVt2cooZoUxQBXRxNN0fzXb2vAiEAvHo8IVdirEzFl86tauhbBDIBStrfmcPn25BR6APnCoE=",
        Domain.Result to "MEUCIQD/XTIz17T6uvCXwFZbuT5MJCaXkOmxJTTpjp5jxTKSNQIgYxmmqf6/rQXmA4eHZNSHJSf2/ERZUW+RbeSZ9DRIODM=",
    )
    const val WITHOUT_DOMAIN = "MEUCIQDnm2qVn/LAGjoMEFHosL3V7g4s84X4APuH42KvfdkiJwIgAXfwr+t20e7pT9WBT5FacKiQsNqz29Y/Jr9ABNGETd4="
    const val WITHOUT_ZERO = "MEUCIQDxmGQ/OeWFcDpPiSvppk8V8QSwH1txBacH0oMBBrnf1wIgEaAJwZnl1roDjwrM8rIc6uKgz26UsT/OaGxApQl16zQ="
}

class SignatureTest {

    private val key = PublicKey.parse(Signed.KEY)
    private val payload = Signed.PAYLOAD.encodeToByteArray()
    private fun signature(domain: Domain) = Base64.decode(Signed.by.getValue(domain))

    @Test
    fun aKeyIsKnownByItsHash() {
        assertEquals(Signed.KEY_ID, key.id)
        assertEquals(Signed.KEY, key.base64)
        assertEquals(key, PublicKey.parse(Signed.KEY))
        assertNotEquals(key, PublicKey.parse(Signed.OTHER))
    }

    @Test
    fun sha256IsSha256() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex("abc".encodeToByteArray()))
    }

    @Test
    fun theSignedBytesAreDomainZeroPayload() =
        assertContentEquals("cv-admin/v1/answer\u0000{}".encodeToByteArray(), signingInput(Domain.Answer, "{}".encodeToByteArray()))

    @Test
    fun aSignatureCountsInItsOwnDomainOnly() {
        for (signed in Domain.entries) for (asked in Domain.entries) {
            assertEquals(signed == asked, verify(key, asked, payload, signature(signed)), "$signed as $asked")
        }
        for (s in listOf(Signed.WITHOUT_DOMAIN, Signed.WITHOUT_ZERO)) {
            Domain.entries.forEach { assertFalse(verify(key, it, payload, Base64.decode(s))) }
        }
    }

    @Test
    fun anotherKeyDidNotSignIt() =
        assertFalse(verify(PublicKey.parse(Signed.OTHER), Domain.Request, payload, signature(Domain.Request)))

    @Test
    fun everyChangedBitIsNoticed() {
        val good = signature(Domain.Request)
        assertTrue(verify(key, Domain.Request, payload, good))
        fun flipped(b: ByteArray, bit: Int) = b.copyOf().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl bit % 8)).toByte() }
        for (bit in 0 until payload.size * 8) assertFalse(verify(key, Domain.Request, flipped(payload, bit), good), "payload bit $bit")
        for (bit in 0 until good.size * 8) assertFalse(verify(key, Domain.Request, payload, flipped(good, bit)), "signature bit $bit")
        for (n in 0 until good.size) assertFalse(verify(key, Domain.Request, payload, good.copyOf(n)), "cut to $n")
        assertFalse(verify(key, Domain.Request, payload, good + 0))
    }

    /** Wycheproof: signatures that have fooled real libraries. */
    @Test
    fun wycheproof() {
        val file = testdata("ecdsa_secp256r1_sha256_test.json")
        fun JsonValue.at(name: String) = (this as JsonValue.Fields).values.getValue(name)
        fun JsonValue.text(name: String) = (at(name) as JsonValue.Text).value
        fun JsonValue.list(name: String) = (at(name) as JsonValue.Items).values
        var valid = 0
        var invalid = 0
        val wrong = ArrayList<String>()
        for (group in parseStrictJson(file).list("testGroups")) {
            val k = PublicKey.of(group.text("publicKeyDer").hexToByteArray())
            for (t in group.list("tests")) {
                val expected = when (t.text("result")) {
                    "valid" -> true.also { valid++ }
                    "invalid" -> false.also { invalid++ }
                    else -> error("another kind of result")
                }
                val got = verifyMessage(k, t.text("msg").hexToByteArray(), t.text("sig").hexToByteArray())
                if (got != expected) wrong += "${t.at("tcId")} ${t.text("comment")}: $got"
            }
        }
        assertEquals(emptyList(), wrong)
        assertEquals(174 to 310, valid to invalid)
    }

    @Test
    fun aKeyIsWrittenInOneWayOnly() {
        PublicKey.parse(SMALL_X)
        val der = Base64.decode(Signed.KEY)
        val refused = mapOf(
            "off the curve" to OFF_CURVE,
            "the point 0, 0" to ZERO,
            "x + p for x" to SMALL_X_PLUS_P,
            "empty" to "",
            "cut" to Base64.encode(der.copyOf(90)),
            "longer" to Base64.encode(der + 0),
            "the bare point" to Base64.encode(der.copyOfRange(26, 91)),
            "another curve" to Base64.encode(der.copyOf().also { it[22] = 8 }),
            "a compressed form" to Base64.encode(der.copyOf().also { it[26] = 2 }),
            "a hybrid form" to Base64.encode(der.copyOf().also { it[26] = (6 + (it[90].toInt() and 1)).toByte() }),
            "no padding" to Signed.KEY.trimEnd('='),
            "a line feed" to Signed.KEY + "\n",
            "the URL alphabet" to Signed.KEY.replace('+', '-').replace('/', '_'),
            // The last digit before "==" has four bits that decode to nothing.
            "loose last bits" to Signed.KEY.dropLast(3) + "R==",
        )
        for ((why, k) in refused) {
            assertNotEquals(Signed.KEY, k, why)
            assertFailsWith<MalformedMessage>("accepted: $why") { PublicKey.parse(k) }
        }
    }

    private companion object {
        /** x = 5, and the same point with x written as 5 + p, which also fits in 32 bytes. */
        const val SMALL_X = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAVFkkO5qlgYBv6RO86ZgXreEcpQPGTZo8UzQVwIMkj7zA=="
        const val SMALL_X_PLUS_P = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE/////wAAAAEAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAARFkkO5qlgYBv6RO86ZgXreEcpQPGTZo8UzQVwIMkj7zA=="
        const val OFF_CURVE = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAVFkkO5qlgYBv6RO86ZgXreEcpQPGTZo8UzQVwIMkj7zQ=="
        const val ZERO = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=="
    }
}
