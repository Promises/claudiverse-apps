package dev.claudiverse.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.claudiverse.app.spawn.FleetsViewModel
import dev.claudiverse.core.Fleet
import dev.claudiverse.core.fleetPauseConfirm
import dev.claudiverse.core.pauseLabel

/**
 * The fleets, each with its pause, as the web panel's Fleets: a badge while it
 * is paused ("Paused since 14:02") and one button to pause or resume. A pause
 * freezes every seat of the fleet, so it asks first; a resume does not.
 */
@Composable
fun FleetsScreen(vm: FleetsViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf<Fleet?>(null) }
    confirming?.let { f ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text("Pause ${f.fleet}?") },
            text = {
                Text(fleetPauseConfirm(f) + " Model calls are refused and what is sent to its seats is held until it resumes; its runner slots claim nothing.")
            },
            confirmButton = {
                TextButton(onClick = { confirming = null; vm.setPaused(f.fleet, true) }) { Text("Pause", color = StatusColors.paused) }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Cancel") } },
        )
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ui.problem?.let { p -> item { Text(p, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) } }
        if (ui.loading && ui.fleets.isEmpty()) item { CircularProgressIndicator(Modifier.size(24.dp)) }
        if (!ui.loading && ui.fleets.isEmpty()) item { Text("No fleets.", style = MaterialTheme.typography.bodyMedium) }
        items(ui.fleets, key = { it.fleet }) { f ->
            FleetRow(f, canChange = ui.canChange, busy = f.fleet in ui.busy,
                onPause = { confirming = f }, onResume = { vm.setPaused(f.fleet, false) })
        }
    }
}

@Composable
private fun FleetRow(f: Fleet, canChange: Boolean, busy: Boolean, onPause: () -> Unit, onResume: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(f.fleet, style = MaterialTheme.typography.titleMedium)
                val seats = "${f.seats.size} seat${if (f.seats.size == 1) "" else "s"}"
                val runners = f.runners.size.takeIf { it > 0 }?.let { ", $it runner slot${if (it == 1) "" else "s"}" }.orEmpty()
                Text(seats + runners, style = MaterialTheme.typography.bodySmall, color = muted)
                pauseLabel(f)?.let { Pill(it, StatusColors.paused) }
            }
            if (canChange) OutlinedButton(onClick = if (f.paused) onResume else onPause, enabled = !busy) {
                Text(if (f.paused) "Resume" else "Pause")
            }
        }
    }
}
