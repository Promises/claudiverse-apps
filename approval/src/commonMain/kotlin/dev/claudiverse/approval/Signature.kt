package dev.claudiverse.approval

import kotlin.io.encoding.Base64

/** What a message is for. It is signed along with the payload, so one kind never passes for another. */
public enum class Domain(internal val text: String) {
    Request("cv-admin/v1/request"),
    Answer("cv-admin/v1/answer"),
    Result("cv-admin/v1/result"),
}

/**
 * A P-256 public key as the protocol writes it: base64 of its
 * SubjectPublicKeyInfo, always 91 bytes with an uncompressed point.
 */
public class PublicKey private constructor(private val spki: ByteArray) {

    /** The key id, or fingerprint: SHA-256 of the 91 bytes, 64 lower-case hex digits. */
    public val id: String = sha256Hex(spki)

    /** As it goes into a message or onto a command line. */
    public val base64: String get() = Base64.encode(spki)

    /** 0x04, X and Y: what Apple's Security framework takes. */
    internal val point: ByteArray get() = spki.copyOfRange(SPKI_PREFIX.size, spki.size)

    internal val encoded: ByteArray get() = spki.copyOf()

    override fun equals(other: Any?): Boolean = other is PublicKey && spki.contentEquals(other.spki)
    override fun hashCode(): Int = id.hashCode()
    override fun toString(): String = "PublicKey($id)"

    public companion object {
        /** Reads a key, or throws [MalformedMessage] when it is not a point on P-256 written in the one allowed way. */
        @Throws(MalformedMessage::class)
        public fun parse(base64: String): PublicKey = of(decodeBase64(base64, "public key"))

        internal fun of(spki: ByteArray): PublicKey {
            val prefixed = spki.size == SPKI_SIZE && SPKI_PREFIX.indices.all { spki[it] == SPKI_PREFIX[it] }
            if (!prefixed || spki[SPKI_PREFIX.size] != UNCOMPRESSED) throw MalformedMessage("not a P-256 public key")
            val key = PublicKey(spki.copyOf())
            if (!isOnP256(key)) throw MalformedMessage("not a point on P-256")
            return key
        }

        private const val SPKI_SIZE = 91
        private const val UNCOMPRESSED: Byte = 4

        /** The part of the 91 bytes that says "EC, secp256r1" and is the same in every key. */
        private val SPKI_PREFIX = "3059301306072a8648ce3d020106082a8648ce3d030107034200".hexToByteArray()
    }
}

/** The exact bytes a signature is made over: the domain, a zero byte, the payload. */
public fun signingInput(domain: Domain, payload: ByteArray): ByteArray =
    domain.text.encodeToByteArray() + 0 + payload

/**
 * Whether [signature] is [key]'s ECDSA signature with SHA-256, in DER, over
 * [payload] in [domain]. The DER is checked here and not left to the platform,
 * so that Android, macOS and the host take exactly the same signatures.
 */
public fun verify(key: PublicKey, domain: Domain, payload: ByteArray, signature: ByteArray): Boolean =
    verifyMessage(key, signingInput(domain, payload), signature)

internal fun verifyMessage(key: PublicKey, message: ByteArray, signature: ByteArray): Boolean =
    isStrictDer(signature) && platformVerify(key, message, signature)

/** SHA-256 as 64 lower-case hex digits: the form of every hash and key id in the protocol. */
public fun sha256Hex(bytes: ByteArray): String = platformSha256(bytes).toHexString()

/** Standard base64 with padding, and only the one spelling an encoder gives. */
internal fun decodeBase64(text: String, what: String): ByteArray {
    val bytes = try {
        Base64.decode(text)
    } catch (_: IllegalArgumentException) {
        throw MalformedMessage("the $what is not base64")
    }
    if (Base64.encode(bytes) != text) throw MalformedMessage("the $what is not base64 as an encoder writes it")
    return bytes
}

/**
 * SEQUENCE of two INTEGERs and nothing else: short lengths, no needless zero
 * bytes, both positive and at most 256 bits. Zero is refused here as well:
 * a Java version once took r = s = 0 for a signature by anybody.
 */
private fun isStrictDer(sig: ByteArray): Boolean {
    if (sig.size < 8 || sig.size > 72 || sig[0] != SEQUENCE || sig[1].toInt() != sig.size - 2) return false
    val second = afterInteger(sig, 2) ?: return false
    return afterInteger(sig, second) == sig.size
}

/** Where the INTEGER that starts at [at] ends; null when it is not an allowed one. */
private fun afterInteger(sig: ByteArray, at: Int): Int? {
    if (at + 2 > sig.size || sig[at] != INTEGER) return null
    val length = sig[at + 1].toInt()
    val first = at + 2
    if (length !in 1..33 || first + length > sig.size) return null
    if (sig[first] < 0) return null
    if (sig[first].toInt() == 0) {
        // A zero byte is there only to keep a high bit from meaning "negative"; the number zero has none.
        if (length == 1 || sig[first + 1] >= 0) return null
    } else if (length == 33) return null
    return first + length
}

private const val SEQUENCE: Byte = 0x30
private const val INTEGER: Byte = 0x02

/** Whether the key's point satisfies the curve's equation. */
internal expect fun isOnP256(key: PublicKey): Boolean

/** The platform's ECDSA P-256 with SHA-256 over the whole [message]; [signature] is strict DER already. */
internal expect fun platformVerify(key: PublicKey, message: ByteArray, signature: ByteArray): Boolean

internal expect fun platformSha256(bytes: ByteArray): ByteArray
