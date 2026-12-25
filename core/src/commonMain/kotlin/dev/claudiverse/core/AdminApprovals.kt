package dev.claudiverse.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Admin approvals as the server relays them: a machine asks for one command as
 * root, the operator's device answers. Nothing here is checked, and nothing
 * here may be shown as if it were: the server can delay, drop, repeat and make
 * up whatever it likes. What a machine really asked or did is only in the
 * envelopes, once the approval module has checked their signatures.
 */

/** A request as the server lists it. All but [envelope] is the server's word, good for a list and for addressing only. */
data class RelayedRequest(
    val id: Long,
    /** Where an answer is sent. Which machine asked is told by the key that signed [envelope]. */
    val hostId: Long,
    val hash: String,
    /** open, answered, closed or expired. */
    val state: String,
    val receivedAt: String?,
    val expiresAt: String?,
    val changedAt: String?,
    /** The signed envelope's own text: check the signature and compute the hash from this. */
    val envelope: String,
) {
    companion object {
        fun from(o: JsonObject) = RelayedRequest(
            o.requireLong("id"), o.requireLong("host_id"), o.requireStr("hash"), o.text("state"),
            o.str("received_at"), o.str("expires_at"), o.str("changed_at"), o.envelope(),
        )
    }
}

/** Requests, newest first. [older]: what to give as `before` for the next page; null when there is none. Not told by how many came: one that cannot be read is left out. */
data class RelayedRequests(val requests: List<RelayedRequest>, val older: Long?)

/**
 * How long a request can still be answered, for a list: "about 4 min left".
 * By the server's word and this device's clock, so never more than a hint:
 * only the machine decides what comes too late.
 */
fun RelayedRequest.timeLeft(now: Long = nowMs()): String {
    val left = ((parseServerTime(expiresAt) ?: return "") - now) / 1_000
    return when {
        left <= 0 -> "its time is over"
        left < 60 -> "less than a minute left"
        else -> "about ${(left + 30) / 60} min left"
    }
}

/**
 * A result as the server lists it, of the last 30 days. There can be several
 * for one request: whoever has the machine's host token can send false ones.
 */
data class RelayedResult(
    /** For [Api.adminResults]' `after` only, and no lasting name: the server's database can go back to a backup. */
    val id: Long,
    val hostId: Long,
    val requestHash: String,
    val receivedAt: String?,
    /** The signed envelope's own text. Kept even when it is nothing valid: that is an alarm, not something to skip. */
    val envelope: String,
) {
    companion object {
        fun from(o: JsonObject) = RelayedResult(
            o.requireLong("id"), o.requireLong("host_id"), o.text("request_hash"), o.str("received_at"), o.envelope(),
        )
    }
}

/** Results after some id, oldest first; [more] wait after these. */
data class RelayedResults(val results: List<RelayedResult>, val more: Boolean)

/** A machine with an admin helper. Its name and key are hints for pairing: a paired machine is its pinned key. */
data class AdminHost(
    val id: Long,
    val name: String,
    val online: Boolean,
    /** Offered, not trusted. Another key than the pinned one is an alarm, never an update. */
    val publicKey: String?,
    val keyChangedAt: String?,
    val seenAt: String?,
    /** While this lies ahead, the machine's requests are not listed. */
    val blockedUntil: String?,
) {
    companion object {
        fun from(o: JsonObject) = AdminHost(
            o.requireLong("id"), o.text("name"), o.flag("online"), o.str("public_key"), o.str("key_changed_at"),
            o.str("seen_at"), o.str("blocked_until"),
        )
    }
}

/** A device's public key as it was offered to the machines. It is valid on none until root enrolls it there. */
data class OfferedDeviceKey(val name: String, val publicKey: String, val offeredAt: String?) {
    companion object {
        fun from(o: JsonObject) = OfferedDeviceKey(o.text("name"), o.text("public_key"), o.str("offered_at"))
    }
}

data class AdminHosts(val hosts: List<AdminHost>, val devices: List<OfferedDeviceKey>)

/** What came of sending an answer. */
sealed interface AnswerDelivery {
    /** The helper said [code]. It is not signed: what happened is in the signed result. */
    data class Said(val code: String) : AnswerDelivery

    /** Nobody confirmed it: it may have arrived or not. Sending the very same answer again is safe. */
    data object NotConfirmed : AnswerDelivery

    /** The server lists the request under another hash than its own: nothing was sent. The operator should be told. */
    data object WrongHash : AnswerDelivery
}

/** The rows that can be read; the others are left out, but not in silence. */
internal fun <T> List<JsonObject>.readable(what: String, read: (JsonObject) -> T): List<T> {
    val rows = mapNotNull { runCatching { read(it) }.getOrNull() }
    if (rows.size < size) CoreLog.info("${size - rows.size} of $size $what cannot be read")
    return rows
}

private const val APPROVALS_TITLE = "admin-approvals"

/**
 * Not a seat: what the server hangs its page for approvals on. Left out of
 * [Api.seats]. A real seat can take the title but not the type, so none can
 * hide itself this way.
 */
val Seat.isAdminApprovals: Boolean get() = title == APPROVALS_TITLE && type == "spawned"

/**
 * A page that says a machine asks for an approval: opening it leads to the
 * approvals and not to a seat. It names only a title, so a seat of that name
 * can cause one too; what waits is only what the list of requests has.
 */
val HumanRequest.isAdminApprovals: Boolean get() = seatTitle == APPROVALS_TITLE

/** Only a JSON string is an envelope's text; an object would have to be written out again, and would not be what was signed. */
private fun JsonObject.envelope(): String = (this["envelope"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

/** Whether an empty list means that nothing waits: only when it was [Read]. */
enum class ApprovalsRead { NotYet, Read, Failed }

/**
 * The requests that wait for an answer, kept current while something watches
 * them: read again on "admin_changed" from `operator:events`, on every
 * (re)join and every [RECHECK_MS], since events can be missed.
 */
class AdminApprovals(private val api: Api, private val socket: PhoenixSocket, private val scope: CoroutineScope) {
    private val openState = MutableStateFlow<List<RelayedRequest>>(emptyList())
    /** Newest first, unchecked. */
    val open: StateFlow<List<RelayedRequest>> = openState.asStateFlow()

    private val readState = MutableStateFlow(ApprovalsRead.NotYet)
    val read: StateFlow<ApprovalsRead> = readState.asStateFlow()

    private val supportedState = MutableStateFlow(true)
    /** False when the server has no admin relay (404). */
    val supported: StateFlow<Boolean> = supportedState.asStateFlow()

    private val changesState = MutableStateFlow(0L)
    /** Goes up whenever something may have changed: read the results again ([readResults]). */
    val changes: StateFlow<Long> = changesState.asStateFlow()

    private val lock = SynchronizedObject()
    private val reading = Mutex()
    private var jobs: List<Job> = emptyList()
    private var channel: PhoenixSocket.Channel? = null
    /** Goes up on every [stop]: a reply to something asked before it is not shown any more. */
    private var watch = 0

    private val readingResults = Mutex()
    private var resultsReadTo = 0L

    fun start() = synchronized(lock) {
        if (jobs.isNotEmpty()) return@synchronized
        val ch = socket.channel(TOPIC).also { channel = it }
        jobs = listOf(
            scope.launch { ch.events.collect { onEvent(it.event) } },
            scope.launch { ch.joined.collect { if (it) refresh() } },
            scope.launch {
                while (isActive) {
                    refresh()
                    delay(RECHECK_MS)
                }
            },
        )
        ch.join()
    }

    /** Also forgets how far the results were read, and the requests: they hold commands and scripts, and whoever signs in next may be somebody else. */
    fun stop() = synchronized(lock) {
        watch++
        // The next server's ids have nothing to do with this one's.
        resultsReadTo = 0
        openState.value = emptyList()
        readState.value = ApprovalsRead.NotYet
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        channel?.leave()
        channel = null
    }

    internal suspend fun onEvent(event: String) {
        if (event == "admin_changed") refresh()
    }

    @Throws(CancellationException::class)
    suspend fun refresh() {
        changesState.update { it + 1 }
        // One at a time, so that an older reply never replaces a newer one.
        reading.withLock {
            val asked = synchronized(lock) { watch }
            try {
                val list = api.adminRequests().requests
                synchronized(lock) {
                    if (watch == asked) {
                        openState.value = list
                        readState.value = ApprovalsRead.Read
                    }
                }
                supportedState.value = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? ApiException)?.httpStatus == 404) {
                    supportedState.value = false
                    openState.value = emptyList()
                }
                synchronized(lock) { if (watch == asked) readState.value = ApprovalsRead.Failed }
                CoreLog.info("admin requests not read: ${e.message}")
            }
        }
    }

    /**
     * Gives [store] every result that was not read yet, page by page. What was
     * read is remembered only while the app runs: the ids are the server's, and
     * one that is wrong, or a database that went back to a backup, would
     * otherwise hide every later result for good. So the first call reads all
     * the server has, which is 30 days.
     *
     * [fromStart]: read all of them again. Do so when an approved request still
     * has no valid result after its time.
     *
     * [store] therefore gets rows it has already: it drops one only when the
     * envelope is exactly the same. If it throws, the page comes again. After
     * [stop] it is given nothing more of what was asked for before.
     */
    @Throws(Exception::class)
    suspend fun readResults(fromStart: Boolean = false, store: suspend (List<RelayedResult>) -> Unit) = readingResults.withLock {
        val asked = synchronized(lock) {
            if (fromStart) resultsReadTo = 0
            watch
        }
        do {
            val from = synchronized(lock) { resultsReadTo }
            val page = api.adminResults(from)
            // Only ever forward, or it could go round for ever.
            val last = page.results.maxOfOrNull { it.id }?.takeIf { it > from } ?: break
            if (synchronized(lock) { watch != asked }) break
            store(page.results)
            val goOn = synchronized(lock) { (watch == asked).also { if (it) resultsReadTo = last } }
        } while (page.more && goOn)
    }

    /**
     * Sends a signed answer, and the very same one again while nobody confirms
     * it: the helper takes a repeat as the same decision and runs nothing
     * twice. [hash] is the one computed from the request that was shown, never
     * the row's own: when they differ, nothing is sent.
     */
    @Throws(Exception::class)
    suspend fun deliver(request: RelayedRequest, hash: String, answer: String): AnswerDelivery {
        if (request.hash != hash) return AnswerDelivery.WrongHash
        for (wait in RESEND_AFTER_MS + null) {
            val code = try {
                api.sendAdminAnswer(request.hostId, hash, answer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The server will not take it, and says why. Anything else may have reached the machine, or may next time.
                val status = (e as? ApiException)?.httpStatus
                if (status in 400..499 && status != 408 && status != 429) throw e
                CoreLog.info("answer not confirmed: ${e.message}")
                UNKNOWN
            }
            if (code != UNKNOWN) return AnswerDelivery.Said(code)
            delay(wait ?: break)
        }
        return AnswerDelivery.NotConfirmed
    }

    private companion object {
        const val TOPIC = "operator:events"
        const val RECHECK_MS = 20_000L

        /** The server's own word, not one of the helper's codes. */
        const val UNKNOWN = "unknown"
        val RESEND_AFTER_MS = listOf(1_000L, 3_000L, 6_000L)
    }
}
