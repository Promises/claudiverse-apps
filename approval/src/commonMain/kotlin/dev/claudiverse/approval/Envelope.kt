package dev.claudiverse.approval

/** What came of opening an envelope. Only [Verified] has anything in it to show or act on. */
public sealed interface Opened {
    /** Signed by the trusted key [keyId], in the domain asked for. [payload] is the exact bytes that were signed. */
    public class Verified(public val payload: ByteArray, public val keyId: String) : Opened

    /** Not a message the protocol allows. */
    public data class Malformed(val why: String) : Opened

    /** It names a key that is not one of those trusted. */
    public data object UnknownKey : Opened

    /** It names a trusted key, but that key did not sign this. Somebody changed or invented it: an alarm. */
    public data object BadSignature : Opened
}

public const val MAX_ENVELOPE: Int = 400 * 1024
public const val MAX_PAYLOAD: Int = 256 * 1024

/**
 * Opens an envelope in the protocol's order, stopping at the first failure.
 * [trusted] gives the pinned or enrolled key for a key id; a key is never
 * taken from the message. What the payload says is not looked at here.
 */
public fun openEnvelope(bytes: ByteArray, domain: Domain, trusted: (keyId: String) -> PublicKey?): Opened {
    val keyId: String
    val payload: ByteArray
    val signature: ByteArray
    try {
        if (bytes.size > MAX_ENVELOPE) throw MalformedMessage("the envelope is too large")
        val fields = parseStrictJson(bytes).exactly(setOf("v", "payload", "key_id", "signature"))
        if (fields["v"] != JsonValue.Number(1)) throw MalformedMessage("an unknown version")
        fun text(name: String) = (fields[name] as? JsonValue.Text)?.value ?: throw MalformedMessage("\"$name\" is not text")
        payload = decodeBase64(text("payload"), "payload")
        if (payload.size > MAX_PAYLOAD) throw MalformedMessage("the payload is too large")
        keyId = text("key_id")
        if (!isSha256Hex(keyId)) throw MalformedMessage("\"key_id\" is not a key id")
        signature = decodeBase64(text("signature"), "signature")
    } catch (e: MalformedMessage) {
        return Opened.Malformed(e.message!!)
    }
    // The id is compared again: a wrong answer from the caller must not become a trusted key.
    val key = trusted(keyId)?.takeIf { it.id == keyId } ?: return Opened.UnknownKey
    if (!verify(key, domain, payload, signature)) return Opened.BadSignature
    return Opened.Verified(payload, keyId)
}

/** 64 lower-case hex digits. */
internal fun isSha256Hex(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }
