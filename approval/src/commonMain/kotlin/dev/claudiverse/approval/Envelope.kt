package dev.claudiverse.approval

import kotlin.io.encoding.Base64

/** What came of opening a message. Only [Valid] has anything in it to show or act on. */
public sealed interface Opened<out T> {
    /** Signed by a trusted key, and everything the protocol asks of its content holds. */
    public class Valid<out T>(public val message: T) : Opened<T>

    /** Not an envelope the protocol allows. Nobody is known to have signed it. */
    public data class Malformed(val why: String) : Opened<Nothing>

    /**
     * A trusted key did sign it, but its content breaks a rule of the
     * protocol: a fault or another version on the machine, not a forgery. It
     * cannot be approved.
     */
    public data class NotAllowed(val why: String) : Opened<Nothing>

    /** It names a key that is not one of those trusted. */
    public data object UnknownKey : Opened<Nothing>

    /** It names a trusted key, but that key did not sign this. Somebody changed or invented it: an alarm. */
    public data object BadSignature : Opened<Nothing>
}

public const val MAX_ENVELOPE: Int = 130 * 1024
public const val MAX_PAYLOAD: Int = 96 * 1024

/**
 * Opens an envelope in the protocol's order, stopping at the first failure.
 * [trusted] gives the pinned key for a key id; a key is never taken from the
 * message. Only then [read] is given the exact bytes that were signed, and the
 * id of the key that signed them.
 */
internal fun <T> openEnvelope(
    bytes: ByteArray, domain: Domain, trusted: (keyId: String) -> PublicKey?, read: (payload: ByteArray, keyId: String) -> T,
): Opened<T> = try {
    if (bytes.size > MAX_ENVELOPE) throw MalformedMessage("the envelope is too large")
    val fields = parseStrictJson(bytes).reader(setOf("v", "payload", "key_id", "signature"))
    if (fields.number("v") != VERSION) throw MalformedMessage("an unknown version")
    val payload = decodeBase64(fields.text("payload"), "payload")
    if (payload.size > MAX_PAYLOAD) throw MalformedMessage("the payload is too large")
    val keyId = fields.hash("key_id")
    val signature = decodeBase64(fields.text("signature"), "signature")
    // The id is compared again: a wrong answer from the caller must not become a trusted key.
    val key = trusted(keyId)?.takeIf { it.id == keyId }
    when {
        key == null -> Opened.UnknownKey
        !verify(key, domain, payload, signature) -> Opened.BadSignature
        else -> try {
            Opened.Valid(read(payload, keyId))
        } catch (e: MalformedMessage) {
            Opened.NotAllowed(e.message!!)
        }
    }
} catch (e: MalformedMessage) {
    Opened.Malformed(e.message!!)
}

/** The envelope of a signed [payload]. Nothing in it needs an escape. */
internal fun envelopeOf(payload: ByteArray, keyId: String, signature: ByteArray): ByteArray =
    """{"v":$VERSION,"payload":"${Base64.encode(payload)}","key_id":"$keyId","signature":"${Base64.encode(signature)}"}""".encodeToByteArray()

/** In the envelope, in each payload and in the signature's domain. */
internal const val VERSION = 1L

/** 64 lower-case hex digits. */
internal fun isSha256Hex(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }

/** The fields of an object that has exactly [names], each read as the type the protocol gives it. */
internal fun JsonValue.Fields.reader(names: Set<String>): FieldReader = FieldReader(exactly(names))

internal class FieldReader(private val fields: Map<String, JsonValue>) {
    fun text(name: String): String = (fields[name] as? JsonValue.Text)?.value ?: wrong(name, "text")
    fun number(name: String): Long = (fields[name] as? JsonValue.Number)?.value ?: wrong(name, "a number")
    fun bool(name: String): Boolean = (fields[name] as? JsonValue.Bool)?.value ?: wrong(name, "true or false")
    fun fields(name: String): JsonValue.Fields = fields[name] as? JsonValue.Fields ?: wrong(name, "an object")
    fun items(name: String): List<JsonValue> = (fields[name] as? JsonValue.Items)?.values ?: wrong(name, "a list")

    fun texts(name: String): List<String> = items(name).map { (it as? JsonValue.Text)?.value ?: wrong(name, "a list of texts") }
    fun objects(name: String): List<JsonValue.Fields> = items(name).map { it as? JsonValue.Fields ?: wrong(name, "a list of objects") }
    fun hash(name: String): String = text(name).also { if (!isSha256Hex(it)) wrong(name, "a SHA-256") }

    private fun wrong(name: String, type: String): Nothing = throw MalformedMessage("\"$name\" is not $type")
}

/** Stops at a rule of the protocol that does not hold. */
internal fun rule(holds: Boolean, otherwise: String) {
    if (!holds) throw MalformedMessage(otherwise)
}
