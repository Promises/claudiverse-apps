package dev.claudiverse.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.claudiverse.core.AdminApprovals
import dev.claudiverse.core.ApprovalsRead
import dev.claudiverse.core.nowMs
import dev.claudiverse.core.relativeTime
import dev.claudiverse.core.timeLeft
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Machines that ask for a command to be approved. Only that they ask, and for
 * how long: nothing here has been checked, so neither the command nor the
 * machine's name is shown, and there is nothing to approve with.
 */
@Composable
fun ApprovalsScreen(approvals: AdminApprovals) {
    val open by approvals.open.collectAsStateWithLifecycle()
    val read by approvals.read.collectAsStateWithLifecycle()
    val supported by approvals.supported.collectAsStateWithLifecycle()
    val now by produceState(nowMs()) {
        while (true) {
            delay(5_000)
            value = nowMs()
        }
    }
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!supported) {
            item { Text("This server has no approvals.", style = MaterialTheme.typography.bodyMedium) }
            return@LazyColumn
        }
        if (read == ApprovalsRead.Failed) item { ErrorBanner("Could not read what waits for you.", onRetry = { scope.launch { approvals.refresh() } }) }
        item {
            Text(
                "Approving is not possible in this app yet. A request that nobody answers runs nothing, and ends by itself.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (open.isEmpty()) {
            val none = when (read) {
                ApprovalsRead.Read -> "No machine is asking."
                ApprovalsRead.NotYet -> "Reading…"
                ApprovalsRead.Failed -> null
            }
            if (none != null) item { Text(none, style = MaterialTheme.typography.bodySmall, color = muted) }
        }
        items(open, key = { it.id }) { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("A machine asks for an approval", style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOf("Waiting", "asked ${relativeTime(r.receivedAt, now)}", r.timeLeft(now)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = muted,
                    )
                }
            }
        }
    }
}
