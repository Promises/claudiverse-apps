package dev.claudiverse.app.spawn

import dev.claudiverse.core.ModelCatalog
import dev.claudiverse.core.spawnModelId
import dev.claudiverse.core.PI
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.claudiverse.app.AppContainer
import dev.claudiverse.core.ApiException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import dev.claudiverse.core.seatTitleFor
import dev.claudiverse.core.FolderTab
import dev.claudiverse.core.HostEvents
import dev.claudiverse.core.NewSeatState
import dev.claudiverse.core.spawnRequest
import kotlinx.coroutines.flow.drop

/**
 * The New seat screen: a machine, a folder (recent or browsed), a title that
 * defaults to the folder's name, a permission mode (auto by default, as the
 * server's spawn), the model and the account pool where the machine's agent
 * offers them, and an optional first prompt. The machines are read again
 * whenever one's agent joins or leaves.
 */
class NewSeatViewModel(private val app: AppContainer) : ViewModel() {

    /** The models this screen offers; read again from the server each time it opens. */
    val models: StateFlow<ModelCatalog> = app.models.catalog.also { app.models.refresh() }

    private val state = MutableStateFlow(NewSeatState())
    val ui: StateFlow<NewSeatState> = state.asStateFlow()

    /** The chosen model's 1M window, where it is a suffix ([ModelChoice.spawnOneM]); off again with each new model. */
    private val oneMState = MutableStateFlow(false)
    val oneM: StateFlow<Boolean> = oneMState.asStateFlow()
    private var load: Job? = null
    private val hostEvents = HostEvents(app.socket, viewModelScope)

    init {
        viewModelScope.launch {
            loadHosts()
            state.value.hosts.firstOrNull { it.online }?.let { pickHost(it.name) }
        }
        hostEvents.start()
        viewModelScope.launch { hostEvents.changes.drop(1).collect { loadHosts() } }
    }

    override fun onCleared() {
        hostEvents.stop()
    }

    /** Read the machines; the one picked stays picked, with what its agent now offers. */
    private suspend fun loadHosts() {
        runCatching { app.api.hosts() }
            .onSuccess { hosts -> state.update { it.copy(hosts = hosts, hostsLoading = false, hostsError = null) } }
            .onFailure { e ->
                val why = if ((e as? ApiException)?.httpStatus == 404) "This server can't spawn seats yet." else "Machines not loaded: ${e.message}"
                state.update { it.copy(hostsLoading = false, hostsError = why) }
            }
    }

    fun pickHost(name: String) {
        if (state.value.hosts.firstOrNull { it.name == name }?.online != true) return
        val picked = state.value.hosts.first { it.name == name }
        // The pool is on by default where the machine lets the seat choose, as the web panel's Start a seat.
        val pooled = picked.spawn?.takeIf { it.offersPool && !it.poolOnly }?.let { true }
        oneMState.value = false
        state.update {
            it.copy(host = name, roots = picked.roots, recents = emptyList(), recentIndex = 0, listing = null, listingError = null,
                spawnError = null, model = null, pooled = pooled, systemPrompt = null)
        }
        load?.cancel()
        load = viewModelScope.launch {
            val recents = runCatching { app.api.recentDirs(name) }.getOrDefault(emptyList())
            // Pick the first recent folder the whitelist allows; with none there is nothing to pick from: start in Browse.
            state.update { s ->
                val first = recents.indexOfFirst { s.allowed(it.path) }
                s.copy(recents = recents, recentIndex = first.coerceAtLeast(0), tab = if (first < 0) FolderTab.Browse else s.tab)
            }
            followTitle()
            browse("")
        }
    }

    fun setTab(tab: FolderTab) {
        state.update { it.copy(tab = tab) }
        followTitle()
    }

    fun pickRecent(index: Int) {
        state.update { s -> if (s.recents.getOrNull(index)?.let { s.allowed(it.path) } == true) s.copy(recentIndex = index) else s }
        followTitle()
    }

    /** Open [path] on the current host ("" lists its roots). The folder you are in is the one used. */
    fun browse(path: String) {
        val host = state.value.host ?: return
        load?.cancel()
        load = viewModelScope.launch {
            runCatching { app.api.listDir(host, path) }
                .onSuccess { l ->
                    // The roots list ("") is the freshest word on the whitelist.
                    state.update { it.copy(listing = l, listingError = null, roots = if (path.isEmpty()) l.dirs else it.roots) }
                }
                .onFailure { e -> state.update { it.copy(listingError = listingError(e)) } }
            followTitle()
        }
    }

    fun setTitle(title: String) = state.update { it.copy(title = title, titleEdited = true, spawnError = null) }
    fun setMode(mode: String) = state.update { it.copy(mode = mode) }
    /** A model's exact id, or null for the machine's default. */
    fun setModel(model: String?) {
        oneMState.value = false
        state.update { it.copy(model = model) }
    }

    fun setOneM(on: Boolean) {
        oneMState.value = on
    }
    fun setPooled(pooled: Boolean) = state.update { it.copy(pooled = pooled) }
    /** "pi" for a pi seat where the machine offers one; null for Claude Code. A system prompt belongs to a pi seat only: it goes with any other kind. */
    fun setRuntime(runtime: String?) = state.update { it.copy(runtime = runtime, systemPrompt = it.systemPrompt.takeIf { runtime == PI }) }
    /** A pi seat's system prompt, a name from its machine's list; null for pi's own coding prompt. */
    fun setSystemPrompt(name: String?) = state.update { it.copy(systemPrompt = name) }
    fun setPiModel(model: String?) = state.update { it.copy(piModel = model) }
    fun setEffort(effort: String?) = state.update { it.copy(effort = effort) }
    fun setPrompt(prompt: String) = state.update { it.copy(prompt = prompt) }

    /** Spawn; on success the screen closes and the snackbar takes over. */
    fun spawn(onAccepted: () -> Unit) {
        val s = state.value
        val host = s.host ?: return
        val path = s.path ?: return
        state.update { it.copy(spawning = true, spawnError = null) }
        viewModelScope.launch {
            // What the web sends: a pi seat runs auto with its model and thinking, no pool.
            // The chosen model with [1m] when its 1M window is asked for and the model takes the suffix.
            val choice = models.value.let { c -> (c.models + c.olderModels).firstOrNull { it.id == s.model } }
            val model = if (choice != null) spawnModelId(choice, oneMState.value) else s.model
            val req = spawnRequest(s.hosts.firstOrNull { it.name == host }, s.mode, model, s.pooled, s.runtime, s.piModel, s.effort,
                systemPrompt = s.systemPrompt)
            runCatching { app.spawns.spawn(host, path, s.title.trim(), req, s.prompt.trim().ifEmpty { null }) }
                .onSuccess {
                    state.update { it.copy(spawning = false) }
                    onAccepted()
                }
                .onFailure { e -> state.update { it.copy(spawning = false, spawnError = spawnError(e, host)) } }
        }
    }

    /** The title follows the folder's name until the user types one. */
    private fun followTitle() = state.update { s ->
        if (s.titleEdited) s else s.copy(title = s.path?.let(::seatTitleFor).orEmpty())
    }

    private fun listingError(e: Throwable): String = when ((e as? ApiException)?.httpStatus) {
        403 -> "Outside this machine's allowed folders"
        404 -> "Folder not found"
        504 -> "The machine did not answer (offline?)"
        // The machine's own refusal, e.g. not_permitted: macOS is holding the folder
        // behind a privacy prompt, and its message says how to grant access.
        502 -> e.message?.substringAfter(": ") ?: "The machine could not list this folder"
        else -> "Not listed: ${e.message}"
    }

    private fun spawnError(e: Throwable, host: String): String = when ((e as? ApiException)?.httpStatus) {
        400 -> "Not spawned: ${e.message?.substringAfter(": ")}"
        403 -> "Not spawned: the folder is outside $host's allowed folders, or this app may not spawn"
        404 -> "Not spawned: unknown machine or folder"
        429 -> "Not spawned: $host is rate-limited, try again in a few seconds"
        504 -> "Not spawned: $host did not answer (offline?)"
        else -> "Not spawned: ${e.message}"
    }
}
