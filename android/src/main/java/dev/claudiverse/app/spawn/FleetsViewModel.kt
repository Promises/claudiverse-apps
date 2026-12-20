package dev.claudiverse.app.spawn

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.claudiverse.app.AppContainer
import dev.claudiverse.core.ApiException
import dev.claudiverse.core.Fleet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class FleetsState(
    val fleets: List<Fleet> = emptyList(),
    val loading: Boolean = true,
    /** An app or super sign-in: only these may pause or resume a fleet. */
    val canChange: Boolean = false,
    /** Fleets with a pause or resume in flight. */
    val busy: Set<String> = emptySet(),
    val problem: String? = null,
)

/**
 * The fleets, each with its pause: one toggle freezes every seat of a fleet
 * (running turns interrupted, model calls refused, sends held, its runner
 * slots claim nothing) and resumes them all. Read again every 10 s, as the
 * web panel's Fleets.
 */
class FleetsViewModel(private val app: AppContainer) : ViewModel() {

    private val state = MutableStateFlow(FleetsState())
    val ui: StateFlow<FleetsState> = state.asStateFlow()

    init {
        viewModelScope.launch {
            val canChange = runCatching { app.api.me().canChangeSettings }.getOrDefault(false)
            state.update { it.copy(canChange = canChange) }
        }
        viewModelScope.launch {
            while (isActive) {
                reload()
                delay(REFRESH_MS)
            }
        }
    }

    suspend fun reload() {
        try {
            val fleets = app.api.fleets().sortedBy { it.fleet.lowercase() }
            state.update { it.copy(fleets = fleets, loading = false, problem = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.update { it.copy(loading = false, problem = "Fleets not read: ${e.message}") }
        }
    }

    /** Pause or resume [fleet]; the screen asks first before a pause. */
    fun setPaused(fleet: String, paused: Boolean) {
        if (fleet in state.value.busy) return
        state.update { it.copy(busy = it.busy + fleet, problem = null) }
        viewModelScope.launch {
            try {
                val p = app.api.setFleetPaused(fleet, paused)
                state.update { s ->
                    s.copy(fleets = s.fleets.map { f -> if (f.fleet == fleet) f.copy(paused = p.paused, pausedSince = p.pausedSince, pausedBy = p.pausedBy) else f })
                }
                reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = if ((e as? ApiException)?.httpStatus == 403) "this sign-in may not pause fleets" else e.message
                state.update { it.copy(problem = "${if (paused) "Not paused" else "Not resumed"}: $why") }
            } finally {
                state.update { it.copy(busy = it.busy - fleet) }
            }
        }
    }

    private companion object {
        const val REFRESH_MS = 10_000L
    }
}
