@file:OptIn(ExperimentalObjCName::class)

package dev.claudiverse.approval

import kotlin.experimental.ExperimentalObjCName
import kotlin.native.ObjCName

/** How a request ended, and whose decision each state comes from. */
@ObjCName(swiftName = "AdminState")
public enum class State(internal val text: String, internal val decision: Decision?) {
    /** It was started and is over. Whether it did what it should is in the exit code. */
    Ran("ran", Decision.Approve),
    Refused("refused", Decision.Refuse),

    /** Nobody answered in time. */
    Expired("expired", null),

    /** The caller went away before there was an answer. */
    Withdrawn("withdrawn", null),

    /** Approved, but a rule of the machine stopped it before it started. */
    Blocked("blocked", Decision.Approve),

    /** Approved, but the system could not start it. */
    Failed("failed", Decision.Approve),
}

/**
 * What became of a request, signed by the machine. Made by [openResult] only.
 * None may ever come: that means "not known", never "did not run".
 */
@ObjCName(swiftName = "AdminResult")
public class Result internal constructor(
    /** Of the signed bytes. A machine makes one result for a request, so two that differ here are two results. */
    internal val payloadHash: String,
    public val requestHash: String,
    public val hostKeyId: String,
    public val state: State,
    /** The key that decided, or null when nobody did. */
    public val deviceKeyId: String?,
    /** 0 to 255, and only when it [State.Ran]. */
    public val exitCode: Int?,
    /** It was stopped at its time limit. */
    public val timeLimit: Boolean,
    /** There was more output than the caller got. */
    public val outputCap: Boolean,
    /**
     * Unix time in seconds, by the machine's clock; null unless it ran. The
     * clock can be set back meanwhile, so [ended] may be before it: never show
     * a negative duration.
     */
    public val started: Long?,
    public val ended: Long,
) {
    public val decision: Decision? get() = state.decision
}

/** Opens a result. [trusted] gives the key pinned at pairing for a key id, or null. */
public fun openResult(envelope: ByteArray, trusted: (keyId: String) -> PublicKey?): Opened<Result> =
    openEnvelope(envelope, Domain.Result, trusted, ::readResult)

internal fun readResult(payload: ByteArray, keyId: String): Result {
    val f = parseStrictJson(payload).reader(
        setOf(
            "v", "type", "host_key_id", "request_sha256", "state", "decision", "device_key_id", "exit_code",
            "time_limit", "output_cap", "started", "ended",
        ),
    )
    rule(f.number("v") == VERSION && f.text("type") == "result", "not a version 1 result")
    rule(f.hash("host_key_id") == keyId, "the result names another machine's key")
    val state = State.entries.firstOrNull { it.text == f.text("state") } ?: throw MalformedMessage("an unknown state")
    rule(f.text("decision") == (state.decision?.text ?: ""), "the decision does not fit the state")
    val device = if (state.decision != null) f.hash("device_key_id") else null
    rule(device != null || f.text("device_key_id").isEmpty(), "a device although nobody decided")

    val ran = state == State.Ran
    val exitCode = f.number("exit_code")
    val started = f.number("started")
    val timeLimit = f.bool("time_limit")
    val outputCap = f.bool("output_cap")
    if (ran) {
        rule(exitCode in 0..255 && started > 0, "it ran, but without an exit code or a start")
    } else {
        rule(exitCode == NO_EXIT_CODE && started == 0L && !timeLimit && !outputCap, "it did not run, but has what only a run has")
    }
    val ended = f.number("ended")
    rule(ended > 0, "no end")
    return Result(
        payloadHash = sha256Hex(payload),
        requestHash = f.hash("request_sha256"),
        hostKeyId = keyId,
        state = state,
        deviceKeyId = device,
        exitCode = if (ran) exitCode.toInt() else null,
        timeLimit = timeLimit,
        outputCap = outputCap,
        started = if (ran) started else null,
        ended = ended,
    )
}

/** What no command can return, for one that never ran. */
private const val NO_EXIT_CODE = 256L

/** Something about a result the operator must be told. */
public enum class Alarm(
    /** To be said as loudly as the app can. The one that is not is a notice. */
    public val loud: Boolean,
) {
    /**
     * Signed by another machine than the one that asked. It says nothing about
     * the request, which stays as it was: never show the command as done.
     */
    WrongMachine(true),

    /** Approved with a key that may only refuse and needs no fingerprint, so any program near it could have done it. */
    RefuseOnlyKeyApproved(true),

    /** Approved with this device's key, but this device did not approve it. */
    NotApprovedHere(true),

    /** Decided by a key the operator does not know. */
    UnknownDevice(true),

    /**
     * Two valid results of the machine say different things. It makes only one,
     * so somebody else uses its key, or it is broken: believe neither.
     */
    TwoResults(true),

    /** Something came as the result that is not one, and no real one did: somebody spoke in the machine's name. */
    FalseResult(true),

    /** The real result is there, and a false one came as well. */
    FalseResultToo(false),

    /** Refused with a key of this device, but this device did not refuse it. Nothing ran. */
    NotRefusedHere(false),
}

/** Key ids of devices, by what each key may do. */
public class KeyIds(public val approve: Set<String>, public val refuseOnly: Set<String>)

/**
 * What this device keeps of a request it was shown: the key that signed the
 * request, and what was decided here, if anything. Store the decision durably
 * BEFORE the answer is sent. Otherwise a crash in between gives a false alarm,
 * and people learn to ignore alarms. [accepted]: the machine's code was
 * "accepted". It is not signed, and only says that nothing need be sent again.
 */
public class Remembered(public val hostKeyId: String, public val decision: Decision?, public val accepted: Boolean = false)

/**
 * Whether the operator must be told something about [result]. A request hash is
 * no secret, and every paired machine can sign a result that names it, so a
 * result counts only from the machine that asked. [remembered] gives what
 * this device keeps for a request hash, or null when it has never seen it.
 *
 * The relay chooses the order in which things arrive, so whoever stores results:
 * - asks this each time a result is SHOWN and keeps no verdict. A false result
 *   that comes before the request it names is found out only afterwards;
 * - keeps every result that came for a request, also what is none. What looks
 *   like a duplicate may be the real one: only [judge] tells, by the signature;
 * - shows a result for a request that was never seen here under the machine
 *   that signed it, and says that this device has not seen the request.
 */
public fun alarmAbout(result: Result, own: KeyIds, others: KeyIds, remembered: (requestHash: String) -> Remembered?): Alarm? {
    val here = remembered(result.requestHash)
    if (here != null && here.hostKeyId != result.hostKeyId) return Alarm.WrongMachine
    val device = result.deviceKeyId ?: return null
    val approved = result.decision == Decision.Approve
    return when {
        approved && (device in own.refuseOnly || device in others.refuseOnly) -> Alarm.RefuseOnlyKeyApproved
        device in own.approve || device in own.refuseOnly -> when {
            here?.decision == result.decision -> null
            approved -> Alarm.NotApprovedHere
            else -> Alarm.NotRefusedHere
        }
        device in others.approve || device in others.refuseOnly -> null
        else -> Alarm.UnknownDevice
    }
}
