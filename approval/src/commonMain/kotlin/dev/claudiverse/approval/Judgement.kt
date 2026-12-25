package dev.claudiverse.approval

/** Where a request stands, as far as this device can tell. */
public sealed interface Standing {
    /** Nothing was decided here, and it may still be open: the only standing with an Approve button. */
    public data object Open : Standing

    /** Nothing was decided here and its time is over. No result came, so it is not known whether it was decided elsewhere. */
    public data object TimeOver : Standing

    /**
     * Decided here; no result yet, and the command may still be running. While
     * not [accepted], send the very same answer again.
     */
    public data class Sent(val decision: Decision, val accepted: Boolean) : Standing

    /**
     * No result that counts, and none is to be expected any more: what
     * happened is not known. Never to be shown as done, nor as not run. The
     * log on the machine has the answer.
     */
    public data class NotConfirmed(val decision: Decision?) : Standing

    /** The machine that asked says how it ended. */
    public class Over(public val result: Result) : Standing
}

/** [alarms]: everything the operator must be told, the loud ones first. */
public class Judgement internal constructor(public val standing: Standing, public val alarms: List<Alarm>)

/**
 * Where [request] stands. To be asked each time it is SHOWN, with nothing kept
 * of the answer: the relay chooses what comes, and in what order.
 *
 * [here] is what this device keeps of it. [results] are the texts of all
 * results that came under its hash, in any order, also those that are
 * nothing valid. [trusted] gives the key pinned at pairing for a key id.
 * An alarm belongs above the standing: "ran" with [Alarm.UnknownDevice] is
 * true, and must not read as usual. So that alarms stay rare, pairing asks for
 * the keys of the operator's other devices first: without them ([others]) every
 * command those approved in the last 30 days is one.
 *
 * When a machine is paired again with a new key, [trusted] may still give the
 * old one, to read what it signed. But when that was is only the signer's own
 * word: whoever has the old key can date a request and its result as they like.
 * So what [Request.hostKeyId] says was signed with a replaced key is shown as
 * just that, never as waiting and never as simply done.
 *
 * [now] is Unix time in seconds by this device's clock, which decides only
 * what is shown and never what the machine takes.
 */
public fun judge(
    request: Request, here: Remembered?, results: List<ByteArray>, trusted: (keyId: String) -> PublicKey?,
    own: KeyIds, others: KeyIds, now: Long,
): Judgement {
    val alarms = LinkedHashSet<Alarm>()
    val real = LinkedHashMap<String, Result>()
    var sawFalse = false
    for (envelope in results) {
        val result = (openResult(envelope, trusted) as? Opened.Valid)?.message?.takeIf { it.requestHash == request.hash }
        if (result == null) {
            sawFalse = true
            continue
        }
        alarmAbout(result, own, others) { Remembered(request.hostKeyId, here?.decision) }?.let(alarms::add)
        if (result.hostKeyId == request.hostKeyId) real[result.payloadHash] = result
    }
    if (real.size > 1) alarms += Alarm.TwoResults
    if (sawFalse) alarms += if (real.isEmpty()) Alarm.FalseResult else Alarm.FalseResultToo

    val decision = here?.decision
    val standing = when {
        real.size == 1 -> Standing.Over(real.values.single())
        real.size > 1 -> Standing.NotConfirmed(decision)
        decision != null ->
            if (now > request.expires + request.timeoutS + CLOCK_SLACK_S) Standing.NotConfirmed(decision) else Standing.Sent(decision, here.accepted)
        now > request.expires + CLOCK_SLACK_S -> Standing.TimeOver
        else -> Standing.Open
    }
    return Judgement(standing, alarms.sortedByDescending { it.loud })
}

/** The two clocks need not agree: a request is over only when it clearly is. */
private const val CLOCK_SLACK_S = 60
