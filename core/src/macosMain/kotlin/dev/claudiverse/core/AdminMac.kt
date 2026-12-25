@file:OptIn(ExperimentalForeignApi::class)

package dev.claudiverse.core

import dev.claudiverse.approval.Decision
import dev.claudiverse.approval.Judgement
import dev.claudiverse.approval.KeyIds
import dev.claudiverse.approval.Opened
import dev.claudiverse.approval.PublicKey
import dev.claudiverse.approval.Remembered
import dev.claudiverse.approval.Request
import dev.claudiverse.approval.UnsignedAnswer
import dev.claudiverse.approval.Alarm
import dev.claudiverse.approval.alarmAbout
import dev.claudiverse.approval.judge
import dev.claudiverse.approval.openRequest
import dev.claudiverse.approval.openResult
import dev.claudiverse.approval.refuse
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/*
 * The approval module as Swift can use it: texts for bytes, and no generic
 * types, which Swift does not see on a Kotlin interface. Nothing is decided here.
 */

/** What came of opening a listed request. Only [Valid] has anything of the machine's in it. */
sealed interface OpenedRequest {
    data class Valid(val request: Request) : OpenedRequest

    /** Not from a machine this Mac is paired with. */
    data object UnknownKey : OpenedRequest

    /** It names a paired machine that did not sign it: an alarm. */
    data object BadSignature : OpenedRequest

    /** Nothing the protocol allows, whoever sent it. */
    data class Unreadable(val why: String) : OpenedRequest
}

fun openRequestText(envelope: String, keys: List<PublicKey>): OpenedRequest =
    when (val o = openRequest(envelope.encodeToByteArray()) { id -> keys.firstOrNull { it.id == id } }) {
        is Opened.Valid -> OpenedRequest.Valid(o.message)
        is Opened.Malformed -> OpenedRequest.Unreadable(o.why)
        is Opened.NotAllowed -> OpenedRequest.Unreadable(o.why)
        Opened.UnknownKey -> OpenedRequest.UnknownKey
        Opened.BadSignature -> OpenedRequest.BadSignature
    }

/** [judge] for a request this Mac may have refused, [refused] being whether it has and [accepted] whether the machine said so. */
fun judgeTexts(
    request: Request, refused: Boolean, accepted: Boolean, results: List<String>, keys: List<PublicKey>, own: KeyIds, others: KeyIds, now: Long,
): Judgement = judge(
    request, if (refused) Remembered(request.hostKeyId, Decision.Refuse, accepted) else null, results.map { it.encodeToByteArray() },
    { id -> keys.firstOrNull { it.id == id } }, own, others, now,
)

/** A refusal, to be signed. There is no such function for an approval: this Mac gives none. */
fun refusal(request: Request, key: PublicKey): UnsignedAnswer = refuse(request, key)

fun UnsignedAnswer.dataToSign(): NSData = toSign.usePinned { NSData.create(bytes = it.addressOf(0), length = it.get().size.toULong()) }

/** The envelope's text. An error when [signature] is not the key's own. */
@Throws(IllegalArgumentException::class)
fun UnsignedAnswer.sealed(signature: NSData): String {
    val bytes = ByteArray(signature.length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), signature.bytes, signature.length) }
    return seal(bytes).decodeToString()
}

/**
 * Every result not read yet ([AdminApprovals.readResults]), for one who keeps
 * them in memory. After an error ask with [fromStart], or what came before
 * the error is missing.
 */
@Throws(Exception::class)
suspend fun AdminApprovals.takeResults(fromStart: Boolean): List<RelayedResult> {
    val all = ArrayList<RelayedResult>()
    readResults(fromStart) { all += it }
    return all
}

/**
 * What must be told about a result whose request the server does not list;
 * null when it is nothing valid, or nothing to tell. [refused]: what this Mac
 * refused, each request's hash with the id of the machine's key that signed it.
 */
fun alarmWithoutRequest(result: String, keys: List<PublicKey>, own: KeyIds, others: KeyIds, refused: Map<String, String>): Alarm? {
    val valid = openResult(result.encodeToByteArray()) { id -> keys.firstOrNull { it.id == id } } as? Opened.Valid ?: return null
    return alarmAbout(valid.message, own, others) { hash -> refused[hash]?.let { Remembered(it, Decision.Refuse) } }
}
