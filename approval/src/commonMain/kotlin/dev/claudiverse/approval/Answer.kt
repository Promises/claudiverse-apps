package dev.claudiverse.approval

public enum class Decision(internal val text: String) { Approve("approve"), Refuse("refuse") }

/** An answer that still needs its signature: sign [toSign], then [seal] it. */
public class UnsignedAnswer internal constructor(private val payload: ByteArray, private val key: PublicKey) {

    /** What the device's key signs, with ECDSA and SHA-256, which hashes it itself. */
    public val toSign: ByteArray get() = signingInput(Domain.Answer, payload)

    /** The envelope to send. An error when [signature] is not the key's own over [toSign]. */
    @Throws(IllegalArgumentException::class)
    public fun seal(signature: ByteArray): ByteArray {
        require(verify(key, Domain.Answer, payload, signature)) { "not signed with the key of this device" }
        return envelopeOf(payload, key.id, signature)
    }
}

/**
 * Yes to [request], with the approve key [key]. [confirmed] are the indexes of
 * the changeable arguments the operator has confirmed, each in its own step
 * before the fingerprint. An error unless they are exactly the request's.
 */
@Throws(IllegalArgumentException::class)
public fun approve(request: Request, confirmed: Set<Int>, key: PublicKey): UnsignedAnswer {
    val indexes = request.changeable.map { it.index }
    require(confirmed == indexes.toSet()) { "changeable arguments are not confirmed" }
    return answer(request, Decision.Approve, indexes, key)
}

/** No to [request]. [key] may be one that can only refuse. */
public fun refuse(request: Request, key: PublicKey): UnsignedAnswer = answer(request, Decision.Refuse, emptyList(), key)

private fun answer(request: Request, decision: Decision, confirmed: List<Int>, key: PublicKey) = UnsignedAnswer(
    // Hashes, numbers and fixed words: nothing here needs an escape.
    ("""{"v":$VERSION,"type":"answer","request_sha256":"${request.hash}","decision":"${decision.text}",""" +
        """"confirmed":[${confirmed.joinToString(",")}],"device_key_id":"${key.id}"}""").encodeToByteArray(),
    key,
)

/**
 * What the machine says about an answer. It is not signed and comes through
 * the relay, so it is for the screen only: what happened is in the [Result].
 */
public enum class AnswerCode(internal val text: String) {
    /** Taken, also when the same answer comes again. An approved command will be run, or a result says why not. */
    Accepted("accepted"),

    /** No such request is open: unknown, expired, withdrawn, or decided otherwise. */
    NotPending("not_pending"),
    ChangeableNotConfirmed("changeable_not_confirmed"),
    BadSignature("bad_signature"),

    /** This device is not enrolled, or no longer. */
    UnknownDevice("unknown_device"),
    DeviceExpired("device_expired"),

    /** An approval with a key that may only refuse. */
    RefuseOnly("refuse_only"),
    Malformed("malformed"),

    /** The machine could not read its list of devices. */
    Internal("internal");

    public companion object {
        /** A code that is not known counts as [Malformed]. */
        public fun of(text: String): AnswerCode = entries.firstOrNull { it.text == text } ?: Malformed
    }
}
