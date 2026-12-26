package dev.claudiverse.app.seat

import dev.claudiverse.core.queueActionNotice
import dev.claudiverse.core.cancellableNow
import dev.claudiverse.core.interruptAfterTooLate
import dev.claudiverse.core.HeldMessage
import dev.claudiverse.core.outboxView
import dev.claudiverse.core.Sends
import dev.claudiverse.core.QueuedPrompt
import dev.claudiverse.core.OutboxRow
import dev.claudiverse.core.ModelCatalog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.claudiverse.app.AppContainer
import dev.claudiverse.core.Seat
import dev.claudiverse.core.SeatLive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import dev.claudiverse.core.ReplayWatch
import android.util.Log
import dev.claudiverse.core.ApiException
import dev.claudiverse.core.RestartPlan
import dev.claudiverse.core.RestartRefused
import dev.claudiverse.core.SeatRestartEvent
import dev.claudiverse.core.restartMarkers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import dev.claudiverse.core.answeredByOpening
import dev.claudiverse.core.nowMs
import dev.claudiverse.core.BackgroundTask
import dev.claudiverse.core.ChannelEvent
import dev.claudiverse.core.QueuedMessage
import dev.claudiverse.core.SeatAgent
import dev.claudiverse.core.SeatFeed
import dev.claudiverse.core.TimelineRow
import dev.claudiverse.core.Transcript
import dev.claudiverse.core.SeatSession
import dev.claudiverse.core.TranscriptItem
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import dev.claudiverse.core.Upload

data class SeatUiState(
    val seat: Seat? = null,
    val live: SeatLive? = null,
    val items: List<TranscriptItem> = emptyList(),
    /** [items] with time dividers, as the transcript draws them. */
    val rows: List<TimelineRow> = emptyList(),
    /** Text the model is writing right now, from stream events; empty between messages. */
    val streaming: String = "",
    val socketConnected: Boolean = false,
    val joined: Boolean = false,
    val joinError: String? = null,
    val sending: Boolean = false,
    /** The effort the seat last ran at, from its latest reply; null until one arrives. */
    val effort: String? = null,
    /** True while a file is uploading. */
    val uploading: Boolean = false,
    /** This seat's messages held in this app (cancellable), oldest first. */
    val queued: List<QueuedMessage> = emptyList(),
    /** Claude's own queue on the seat, in the seat's order; empty from a seat whose mod does not list it. */
    val promptQueue: List<QueuedPrompt> = emptyList(),
    /** Messages the server holds for the busy seat, at most 15 s each; empty from an older server. */
    val held: List<HeldMessage> = emptyList(),
    /** The Outbox panel: Claude's queue, sent but not yet listed, then held (core's outboxView). */
    val outbox: List<OutboxRow> = emptyList(),
    /** The last thing the server said about a send, a question answer or a permission. */
    val notice: String? = null,
    val loadError: String? = null,
    /** True while a stop or resume request is in flight. */
    val acting: Boolean = false,
    /**
     * The permission mode this app last set and the server confirmed. A mod
     * seat does not report its mode (live.permissionMode stays null), so this
     * is the best known one until the seat reports its own.
     */
    val appliedMode: String? = null,
    /** What restarting this seat would do, as the server last planned it; null until asked ([SeatViewModel.planRestart]). */
    val restartPlan: RestartPlan? = null,
    /** True while the plan is being read. */
    val restartPlanning: Boolean = false,
    /** The seat's forks and subagents, in the order they started; main is not one of them. */
    val agents: List<SeatAgent> = emptyList(),
    /** Each agent's own thread, by agent id. */
    val agentThreads: Map<String, Transcript> = emptyMap(),
    /** What the seat runs in the background (shells, monitors, subagents, workflows), as it last reported. */
    val backgroundTasks: List<BackgroundTask> = emptyList(),
    /** The seat's accept-all switch: null until read, and from a server without seat settings (the switch hides). */
    val acceptAll: Boolean? = null,
    /** This sign-in may change seat settings (app or super token). */
    val canChangeSettings: Boolean = false,
    /** A change to accept-all in flight. */
    val acceptAllSaving: Boolean = false,
)

/**
 * One seat, watched live: joins `session:<id>` as an observer, keeps the
 * replay plus every message after it, and acts on the seat (send, answer,
 * decline, permission, interrupt).
 */
class SeatViewModel(private val app: AppContainer, val seatId: Long) : ViewModel() {

    /** The models this screen offers; read again from the server each time it opens. */
    val models: StateFlow<ModelCatalog> = app.models.catalog.also { app.models.refresh() }

    /** Pictures in this seat's messages, loaded through the app's shared cache. */
    val images: TranscriptImages get() = app.images

    /** Videos named in messages, as far as they have been fetched. */
    val videos: SeatVideos get() = app.videos

    fun video(messageKey: String, path: String) = VideoRef(seatId, messageKey, path)

    private val state = MutableStateFlow(SeatUiState())
    val ui: StateFlow<SeatUiState> = state.asStateFlow()

    private val channel = app.socket.channel("session:$seatId", buildJsonObject { put("role", "observer") })
    private val feed = SeatFeed()
    private val sends = Sends(app.api, app.outbox, seatId, viewModelScope)

    /** One seat fetch at a time; restart() abandons a running one (it may be hung) and fetches anew. */
    private val seatFetch = object {
        private var job: kotlinx.coroutines.Job? = null

        suspend fun run() {
            restart()
            job?.join()
        }

        fun restart() {
            job?.cancel()
            job = viewModelScope.launch {
                runCatching { app.api.seat(seatId) }
                    .onSuccess { (seat, live) -> state.update { it.copy(seat = seat, live = live, loadError = null) } }
                    .onFailure { e ->
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.i("claudiverse", "seat $seatId not loaded: ${e.message}")
                        state.update { it.copy(loadError = e.message) }
                    }
            }
        }
    }

    /**
     * A join is answered by a replay; joined without one, the seat would show
     * nothing until reopened. No replay within [REPLAY_WAIT_MS] of a join:
     * join again, once per join (core's [ReplayWatch], as SeatSession does).
     */
    private val replayWatch = ReplayWatch(viewModelScope, REPLAY_WAIT_MS) {
        if (channel.joined.value) {
            Log.i("claudiverse", "seat $seatId: joined but no replay in ${REPLAY_WAIT_MS / 1000} s; joining again")
            channel.join()
        }
    }

    init {
        // Subscribed before join() below: a shared flow drops what is emitted with no subscriber, the replay included.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { channel.events.collect(::onEvent) }
        viewModelScope.launch {
            channel.joined.collect { j ->
                state.update { it.copy(joined = j) }
                if (j) {
                    // A (re)join means the network is up again: fetch the seat now
                    // rather than waiting on a request that may have hung before it.
                    seatFetch.restart()
                    replayWatch.joined()
                } else {
                    replayWatch.unjoined()
                }
            }
        }
        viewModelScope.launch { channel.error.collect { e -> state.update { it.copy(joinError = e) } } }
        viewModelScope.launch { app.socket.connected.collect { c -> state.update { it.copy(socketConnected = c) } } }
        viewModelScope.launch {
            app.outbox.items.collect { all -> state.update { withOutbox(it.copy(queued = all.filter { q -> q.seatId == seatId })) } }
        }
        viewModelScope.launch { sends.sent.collect { state.update(::withOutbox) } }
        // This seat's auto-restarts, drawn in its transcript at their time.
        viewModelScope.launch {
            app.restarts.events.collect { all ->
                val marks = restartMarkers(all, seatId)
                if (marks != feed.markers) {
                    feed.markers = marks
                    publish()
                }
            }
        }
        viewModelScope.launch {
            // Seat status is polled only while the screen is collecting it.
            state.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { watched ->
                while (watched && isActive) {
                    refreshSeat()
                    delay(5_000)
                }
            }
        }
        viewModelScope.launch {
            runCatching { app.api.me() }.getOrNull()?.let { me -> state.update { it.copy(canChangeSettings = me.canChangeSettings) } }
        }
        viewModelScope.launch {
            // Accept-all, read again every 30 s while showing: another app may change it.
            state.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { watched ->
                while (watched && isActive) {
                    refreshAcceptAll()
                    delay(ACCEPT_ALL_POLL_MS)
                }
            }
        }
        channel.join()
        // Opening the seat answers a request that was waiting for the operator.
        // One that arrives while it is on screen is left open, so it still
        // alerts the operator's other devices (core's answeredByOpening).
        viewModelScope.launch {
            var openedAt: Long? = null
            combine(app.humanRequests.open, state.subscriptionCount) { open, watchers -> open[seatId] to (watchers > 0) }
                .collect { (request, showing) ->
                    openedAt = if (showing) openedAt ?: nowMs() else null
                    val at = openedAt
                    if (request != null && at != null && answeredByOpening(request, at)) app.humanRequests.resolve(seatId)
                }
        }
    }

    private suspend fun refreshSeat() = seatFetch.run()


    private fun onEvent(e: ChannelEvent) {
        if (e.event == "replay") replayWatch.replayed()
        if (e.event == "session_ended") {
            state.update { it.copy(notice = "Session ended") }
            return
        }
        when (feed.onEvent(e.event, e.payload)) {
            SeatFeed.Change.TRANSCRIPT -> publish()
            SeatFeed.Change.STREAMING -> state.update { it.copy(streaming = feed.streaming) }
            SeatFeed.Change.QUEUE -> publishQueue()
            SeatFeed.Change.NONE -> Unit
        }
    }

    private fun publish() {
        val t = feed.transcript()
        val agents = feed.agents
        val threads = agents.associate { it.id to feed.agentTranscript(it.id) }
        state.update {
            it.copy(items = t.items, rows = t.rows, streaming = feed.streaming, effort = t.effort, agents = agents, agentThreads = threads,
                backgroundTasks = feed.backgroundTasks)
        }
        sends.onTranscript(t.items)
        publishQueue()
    }

    private fun publishQueue() {
        val queue = feed.promptQueue
        val held = feed.held
        sends.onQueue(queue, held)
        state.update { withOutbox(it.copy(promptQueue = queue, held = held)) }
    }

    private fun withOutbox(s: SeatUiState) = s.copy(outbox = outboxView(s.queued, s.promptQueue, sends.sent.value, s.held))

    /**
     * Send: into Claude's own queue on the seat, to run when the current turn
     * ends. A seat that cannot take it now holds it in the Outbox (core's Sends).
     */
    fun send(text: String) = deliver(text, interrupt = false)

    private fun deliver(text: String, interrupt: Boolean) {
        if (text.isBlank()) return
        // Writing to the seat answers its request for the operator.
        app.humanRequests.resolve(seatId)
        state.update { it.copy(sending = true, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val notice = sends.send(text, interrupt)
            // The reply streams back over the socket: make sure it is alive.
            if (notice == null) app.socket.checkAlive()
            state.update { it.copy(sending = false, notice = notice) }
        }
    }

    /**
     * Answers a question with [response], the text the seat sees. [answers]
     * (core's answerMap, for picked choices) also gives each question its own
     * choice, which the server hands to the seat as the question's answers.
     */
    fun answer(toolUseId: String, response: String, answers: Map<String, String> = emptyMap()) =
        cast("answer", buildJsonObject {
            put("tool_use_id", toolUseId)
            put("response", response)
            if (answers.isNotEmpty()) put("answers", buildJsonObject { answers.forEach { (q, a) -> put(q, a) } })
        }, "Answer sent")

    fun decline(toolUseId: String) =
        cast("decline", buildJsonObject { put("tool_use_id", toolUseId) }, "Question declined")

    /**
     * Answer a permission prompt, and wait for the server to take it: an
     * allow is refused for a token without the app's powers, and that comes
     * back on the reply, not as an event. The card closes only once taken.
     */
    fun permission(requestId: String, allow: Boolean) {
        val decision = if (allow) "allow" else "deny"
        viewModelScope.launch {
            val reply = channel.push("permission_response", buildJsonObject { put("request_id", requestId); put("decision", decision) })
            val status = (reply?.get("status") as? JsonPrimitive)?.contentOrNull
            val reason = ((reply?.get("response") as? JsonObject)?.get("reason") as? JsonPrimitive)?.contentOrNull
            val refusal = when {
                reply == null -> "Not answered: no reply from the server (offline?). The prompt is still open."
                status == "ok" -> null
                else -> "Not answered: " + (reason ?: "the server refused ($status)")
            }
            if (refusal == null) {
                feed.resolveLocally(requestId)
                publish()
            } else state.update { it.copy(notice = refusal) }
        }
    }

    fun interrupt() = cast("interrupt", JsonObject(emptyMap()), "Interrupt sent")

    /** Close the seat on its machine; its status turns stopped as its sidecar disconnects. */
    fun stop() {
        val host = state.value.seat?.host ?: return
        state.update { it.copy(acting = true, notice = "Stopping on $host…") }
        viewModelScope.launch {
            val notice = runCatching { app.api.stopSeat(seatId) }.fold(
                onSuccess = { "Stopped on $host" },
                onFailure = { e ->
                    when ((e as? ApiException)?.httpStatus) {
                        403 -> "Not stopped: its folder is outside $host's allowed folders, or this app may not stop seats"
                        404 -> "Not stopped: no seat by this title runs on $host (renamed since it started?)"
                        422 -> "Not stopped: the seat never reported its machine"
                        504 -> "Not stopped: $host did not answer (offline?)"
                        else -> "Not stopped: ${e.message}"
                    }
                },
            )
            state.update { it.copy(acting = false, notice = notice) }
            refreshSeat()
        }
    }

    /** Start the stopped seat again on its machine; the outcome shows in the app's snackbar. */
    fun resume() {
        val seat = state.value.seat?.takeIf { it.canResume } ?: return
        state.update { it.copy(acting = true, notice = null) }
        viewModelScope.launch {
            val error = runCatching { app.spawns.resume(seat) }.exceptionOrNull()?.let { e ->
                when ((e as? ApiException)?.httpStatus) {
                    400 -> "Not resumed: ${e.message?.substringAfter(": ")}"
                    409 -> "Not resumed: the seat is still running"
                    422 -> "Not resumed: the seat never reported its Claude session or folder"
                    429 -> "Not resumed: ${seat.host} is rate-limited, try again in a few seconds"
                    504 -> "Not resumed: ${seat.host} did not answer (offline?)"
                    else -> "Not resumed: ${e.message}"
                }
            }
            state.update { it.copy(acting = false, notice = error) }
        }
    }

    /** Ask the server what restarting this seat would do: restart, adopt into tmux, or why not now. */
    fun planRestart() {
        if (state.value.restartPlanning) return
        state.update { it.copy(restartPlanning = true) }
        viewModelScope.launch {
            fun skip(reason: String, code: String?) = RestartPlan(sessionId = seatId, title = state.value.seat?.label.orEmpty(),
                host = state.value.seat?.host, action = RestartPlan.SKIP, reason = reason, reasonCode = code,
                clientVersion = null, targetVersion = null)
            val plan = try {
                app.api.planSeatRestart(seatId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RestartRefused) {
                // Refused as not idle enough: its code says whether "Restart anyway" may override it.
                skip(e.message.orEmpty(), e.reasonCode)
            } catch (e: Exception) {
                skip("The server could not plan it: ${e.message}", null)
            }
            state.update { it.copy(restartPlan = plan, restartPlanning = false) }
        }
    }

    /**
     * Restart the seat on its machine's current Claude Code (or adopt it into
     * a tmux seat), following its events until it is done. A seat that is not
     * idle enough is refused in the server's words; [force] ("Restart
     * anyway") restarts one the plan skipped only for an idle check
     * ([forceableSkip]), stopping its running work.
     */
    fun restart(confirmProtected: Boolean = false, force: Boolean = false) {
        val plan = state.value.restartPlan?.takeIf { if (force) forceableSkip(it) != null else it.choosable } ?: return
        if (plan.needsProtectedConfirm && !confirmProtected) return
        val host = plan.host ?: state.value.seat?.host ?: "its machine"
        val doing = when {
            plan.action == RestartPlan.ADOPT -> "Adopting into a tmux seat"
            force -> "Stopping its work and restarting"
            else -> "Restarting"
        }
        state.update { it.copy(acting = true, notice = "$doing on $host…") }
        app.watchRestarts()
        viewModelScope.launch {
            try {
                val id = app.api.restartSeat(seatId, confirmProtected = confirmProtected, force = force)
                // One final event follows "started"; a machine that never sends it leaves a line saying so, not a stuck seat.
                val done = withTimeoutOrNull(RESTART_WAIT_MS) {
                    app.restarts.events.mapNotNull { all -> all.lastOrNull { it.restartId == id && it.finished } }.first()
                }
                state.update { it.copy(notice = done?.let(::restartOutcome) ?: "Restart sent; $host has not said how it went yet", restartPlan = null) }
                refreshSeat()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RestartRefused) {
                // Forced and still refused: an older machine that will not stop a busy seat, said in its words.
                val anyway = if (e.canForce && !force) " (Restart anyway is in the ⋮ menu)" else ""
                state.update { it.copy(notice = "Not restarted: ${e.message}$anyway", restartPlan = null) }
            } catch (e: Exception) {
                val why = when ((e as? ApiException)?.httpStatus) {
                    403 -> "this app may not restart seats"
                    404 -> "the server does not know this seat"
                    504 -> "$host did not answer (offline?)"
                    else -> e.message
                }
                state.update { it.copy(notice = "Not restarted: $why", restartPlan = null) }
            } finally {
                state.update { it.copy(acting = false) }
                app.unwatchRestarts()
            }
        }
    }

    /**
     * Pause (freeze) or resume this seat: paused, its running turn is
     * interrupted, its model calls refused and what is sent to it held; resumed,
     * it gets what was held. A seat paused through its fleet resumes with it.
     */
    fun setPaused(paused: Boolean) {
        state.update { it.copy(acting = true, notice = null) }
        viewModelScope.launch {
            val notice = try {
                val seat = app.api.setSeatPaused(seatId, paused)
                state.update { it.copy(seat = seat) }
                if (paused) "Paused: model calls refused, sends held until it resumes" else "Resumed: it gets what was held"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = if ((e as? ApiException)?.httpStatus == 403) "this sign-in may not pause seats" else e.message
                "${if (paused) "Not paused" else "Not resumed"}: $why"
            }
            state.update { it.copy(acting = false, notice = notice) }
            refreshSeat()
        }
    }

    /** The screen is visible again: a socket may have died while it was not. */
    fun onResume() = app.socket.checkAlive()

    /** `/model` and `/effort` are slash commands: sent as messages, queued while the seat is busy. */
    fun setModel(alias: String) = send("/model $alias")

    fun setEffort(level: String) = send("/effort $level")

    /** Set the seat's Claudiverse tools; null returns them to the default for how it was started. */
    fun setTools(level: String?) = changeAccess(if (level == null) "Tools back to their default" else "Tools set to $level") {
        app.api.setAccess(seatId, level)
    }

    /** Allow or forbid paging, for [minutes] or until changed; null for the default. */
    fun setNotify(allow: Boolean?, minutes: Int?) = changeAccess(
        when (allow) {
            null -> "Paging back to its default"
            true -> "May page you" + (minutes?.let { " for ${duration(it)}" } ?: "")
            false -> "May not page you" + (minutes?.let { " for ${duration(it)}" } ?: "")
        },
    ) { app.api.setNotify(seatId, allow, minutes) }

    private fun duration(minutes: Int) = if (minutes % 1440 == 0) "${minutes / 1440} d" else "${minutes / 60} h"

    private fun changeAccess(done: String, call: suspend () -> Unit) {
        viewModelScope.launch {
            val notice = runCatching { call() }.fold(
                onSuccess = { done },
                onFailure = { e ->
                    when ((e as? ApiException)?.httpStatus) {
                        403 -> "Not changed: this needs the app's own token"
                        404 -> "Not changed: this server has no access settings yet"
                        else -> "Not changed: ${e.message}"
                    }
                },
            )
            state.update { it.copy(notice = notice) }
            refreshSeat()
        }
    }

    fun setPermissionMode(mode: String) {
        viewModelScope.launch {
            // A mod seat's mode is switched by its machine's agent pressing Shift+Tab
            // in its pane (server bc45601): the server's sentence says why it could
            // not (mid-turn, a dialog open, the agent offline or silent).
            val result = runCatching { app.api.setPermissionMode(seatId, mode) }
            val notice = result.fold(
                onSuccess = { applied -> "Mode set to $applied" },
                onFailure = { e ->
                    val why = e.message?.substringAfter(": ")
                    when ((e as? ApiException)?.httpStatus) {
                        409 -> "Mode not changed: $why"
                        503, 504 -> "Mode not changed: $why"
                        else -> "Mode not changed: ${e.message}"
                    }
                },
            )
            state.update { s -> s.copy(notice = notice, appliedMode = result.getOrNull() ?: s.appliedMode) }
            // The seat reports its mode within ~2 s; show it, not what was tapped.
            delay(2_500)
            refreshSeat()
        }
    }

    /**
     * Upload [files] in order, then tell the seat about all of them in one
     * message (core's wording, as the Mac sends), the note last. The message
     * goes through [send], into Claude's queue.
     */
    fun sendFiles(files: List<Upload>, note: String) {
        if (files.isEmpty()) return
        app.humanRequests.resolve(seatId)
        state.update { it.copy(uploading = true, notice = null) }
        viewModelScope.launch {
            runCatching { files.map { app.api.uploadFile(seatId, it) } }
                .onSuccess { uploaded ->
                    state.update { it.copy(uploading = false) }
                    send(SeatSession.filesMessage(uploaded, note))
                }
                .onFailure { e ->
                    val why = if ((e as? ApiException)?.httpStatus == 404) "this server cannot take files yet" else e.message
                    state.update { it.copy(uploading = false, notice = "Not sent: $why") }
                }
        }
    }

    /** Send a held message now, into Claude's queue; [interrupt] also interrupts main's turn. */
    fun forceSend(id: Long, interrupt: Boolean = false) {
        viewModelScope.launch {
            val notice = runCatching { app.outbox.forceSend(id, interrupt) }.fold(
                onSuccess = { r ->
                    when (r.status) {
                        "delivered" -> { app.socket.checkAlive(); null }
                        "busy" -> "Not sent: this server cannot queue into a busy seat — still held"
                        else -> "Not sent: ${r.hint ?: r.status} — still held"
                    }
                },
                onFailure = { "Not sent: ${it.message} — still held" },
            )
            state.update { it.copy(notice = notice) }
        }
    }

    fun unqueue(id: Long) = app.outbox.remove(id)

    fun dismissNotice() = state.update { it.copy(notice = null) }

    /** What was typed to this seat but not sent, kept while the operator looks at other seats. */
    val draft: String get() = app.drafts.get(seatId)

    fun saveDraft(text: String) = app.drafts.set(seatId, text)

    /** Read the seat's accept-all; keyed by its title, so not before the seat has loaded. */
    private suspend fun refreshAcceptAll() {
        val title = state.value.seat?.title ?: run { delay(1_000); state.value.seat?.title } ?: return
        runCatching { app.api.seatSetting(title) }
            .onSuccess { s -> state.update { it.copy(acceptAll = s?.acceptAll) } }
            .onFailure { e -> if (e is CancellationException) throw e }
    }

    /**
     * Turn accept-all on or off. On, the server answers every permission
     * prompt this seat relays with allow (plan approvals and questions still
     * come to the operator); the screen asks twice before turning it on.
     */
    fun setAcceptAll(on: Boolean) {
        val title = state.value.seat?.title ?: return
        state.update { it.copy(acceptAllSaving = true) }
        viewModelScope.launch {
            val result = runCatching { app.api.setAcceptAll(title, on) }
            if (result.exceptionOrNull() is CancellationException) throw result.exceptionOrNull()!!
            state.update { s ->
                result.fold(
                    onSuccess = { r -> s.copy(acceptAll = r.acceptAll, acceptAllSaving = false) },
                    onFailure = { e -> s.copy(acceptAllSaving = false, notice = "Accept all not changed: ${e.message}") },
                )
            }
        }
    }

    /**
     * A queued row's Send now. Held in this app: deliver it now, interrupting
     * the running turn. In Claude's queue (or just sent): interrupt the running
     * turn, and Claude runs its queue in order.
     */
    fun sendNowRow(row: OutboxRow) {
        val held = row.heldId
        val onServer = row.messageId.takeIf { row.kind == OutboxRow.Kind.SERVER_HELD }
        val piItem = row.queueItemId
        when {
            held != null -> forceSend(held, interrupt = true)
            onServer != null -> sendHeldNow(onServer)
            // A pi seat's waiting follow-up: make it steer the running run.
            piItem != null && row.canSteer -> queueAction(piItem, steer = true)
            // A pi seat's steer already enters at the next step; one entering the run is on its way.
            piItem != null -> state.update { it.copy(notice = "It already steers at the next step") }
            else -> interrupt()
        }
    }

    /**
     * A queued row's remove: cancels a message held in this app, or one the
     * server still holds (until it goes to the seat); one in Claude's queue
     * cannot be taken back, so say so.
     */
    fun removeRow(row: OutboxRow) {
        val held = row.heldId
        val onServer = row.messageId.takeIf { row.kind == OutboxRow.Kind.SERVER_HELD }
        when {
            !cancellableNow(row, nowMs()) -> state.update { it.copy(notice = CANNOT_TAKE_BACK) }
            held != null -> unqueue(held)
            onServer != null -> cancelHeld(onServer)
            row.queueItemId != null -> queueAction(row.queueItemId!!, steer = false)
            else -> state.update { it.copy(notice = CANNOT_TAKE_BACK) }
        }
    }

    /** Delete, or make steer, a waiting entry of this pi seat's own queue. */
    private fun queueAction(itemId: String, steer: Boolean) {
        viewModelScope.launch {
            val notice = runCatching { if (steer) app.api.steerQueueItem(seatId, itemId) else app.api.deleteQueueItem(seatId, itemId) }.fold(
                onSuccess = { queueActionNotice(it, steer) },
                onFailure = { (if (steer) "Not steered: " else "Not deleted: ") + it.message },
            )
            state.update { it.copy(notice = notice) }
        }
    }

    /** Take back a message the server holds; once it has gone to the seat, say so. */
    private fun cancelHeld(messageId: String) {
        viewModelScope.launch {
            val notice = runCatching { app.api.cancelHeld(messageId) }.fold(
                onSuccess = { if (it == "too_late") CANNOT_TAKE_BACK else null },
                onFailure = { "Not taken back: ${it.message}" },
            )
            state.update { it.copy(notice = notice) }
        }
    }

    /**
     * Send a message the server holds at once, interrupting the running turn.
     * One that has already gone out and still waits in Claude's queue: interrupt,
     * so Claude runs its queue now; one already running is left alone.
     */
    private fun sendHeldNow(messageId: String) {
        viewModelScope.launch {
            val notice = runCatching { app.api.sendHeldNow(messageId) }.fold(
                onSuccess = { r ->
                    when {
                        r.delivered -> { app.socket.checkAlive(); null }
                        r.status == "too_late" ->
                            if (interruptAfterTooLate(messageId, state.value.promptQueue)) { interrupt(); null }
                            else SeatSession.ALREADY_SENT
                        r.status == "cancelled" -> "Not sent: it was taken back"
                        else -> "Not sent: ${r.hint ?: r.status}"
                    }
                },
                onFailure = { "Not sent: ${it.message}" },
            )
            state.update { it.copy(notice = notice) }
        }
    }

    private fun cast(event: String, payload: JsonObject, okNotice: String?): Boolean {
        val sent = channel.cast(event, payload)
        state.update { it.copy(notice = if (sent) okNotice else "Not connected — $event not sent") }
        return sent
    }

    override fun onCleared() {
        channel.leave()
    }
}

private const val RESTART_WAIT_MS = 5 * 60_000L
private const val ACCEPT_ALL_POLL_MS = 30_000L
/** How long a joined seat waits for its replay before joining again; the same wait as core's SeatSession. */
private const val REPLAY_WAIT_MS = 15_000L

internal const val CANNOT_TAKE_BACK = "Already in Claude's queue: Claude Code cannot take back a queued message"

/** What a finished restart did, in a line: "Restarted on 2.1.296", "Adopted into a tmux seat", or why not. */
internal fun restartOutcome(e: SeatRestartEvent): String = when (e.outcome) {
    "restarted" -> "Restarted" + (e.newVersion?.let { " on $it" } ?: "") + (if (e.killed) " (its old process had to be killed)" else "")
    "adopted" -> "Adopted into a tmux seat" + (e.newVersion?.let { " on $it" } ?: "") + (e.note?.let { ". $it" } ?: "")
    "skipped" -> "Not restarted: " + (e.reason ?: "the machine skipped it")
    "failed" -> when {
        e.leftStopped -> "Stopped and not started again: " + (e.reason ?: "no reason given")
        e.unconfirmed -> "Started again, but it has not registered yet; it may be running: " + (e.reason ?: "no reason given")
        else -> "Restart failed: " + (e.reason ?: "no reason given")
    }
    else -> "Restart ${e.outcome}"
}
