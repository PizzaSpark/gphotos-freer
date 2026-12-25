package com.seanti.gphotosfreer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Automatic backup of folders. Each account has its own. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackupCard(state: HomeState, actions: Actions) = Panel {
    val backup = state.backup
    val others = state.backups.filter { it.email != state.email }
    Text("Automatic backup", style = MaterialTheme.typography.titleLargeEmphasized)
    Text(
        when {
            backup == null -> "Back up new photos and videos by themselves, every few hours on Wi-Fi. Turn off backup in the Google Photos app first, or it can use your storage."
            else -> "${backup.folders.values.joinToString()}, every few hours on Wi-Fi. " + (backup.lastRun?.let { "Last backup: $it." } ?: "Not run yet.")
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    others.forEach {
        Text("Also on for ${it.email}: ${it.folders.values.joinToString()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (backup == null) {
        FilledTonalButton(actions.chooseFolders, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Choose folders") }
    } else {
        FilledTonalButton(actions.backUp, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Back up now") }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            TextButton(actions.chooseFolders, ButtonDefaults.shapes(), enabled = !state.busy) { Text("Change folders") }
            TextButton({ actions.saveBackup(emptyList()) }, ButtonDefaults.shapes(), enabled = !state.busy) { Text("Turn off") }
        }
    }
    state.folders?.let { Folders(it, state.email.orEmpty(), backup?.folders?.keys.orEmpty(), others, actions) }
}

@Composable
private fun Folders(folders: List<BackupFolder>, email: String, before: Set<String>, others: List<BackupSettings>, actions: Actions) {
    var chosen by remember { mutableStateOf(before) }
    AlertDialog(
        onDismissRequest = actions.closeFolders,
        title = { Text("Which folders?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("They're backed up to $email, with everything already in them.")
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(folders, key = { it.id }) { folder ->
                        Row(
                            Modifier.fillMaxWidth().toggleable(folder.id in chosen, role = Role.Checkbox) { on -> chosen = if (on) chosen + folder.id else chosen - folder.id },
                            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                        ) {
                            Checkbox(folder.id in chosen, null)
                            Column(Modifier.weight(1f)) {
                                Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                folder.place?.let { Text("in $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                others.filter { folder.id in it.folders }.forEach {
                                    Text("Also goes to ${it.email}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text("${folder.count}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ actions.saveBackup(folders.filter { it.id in chosen }) }, enabled = chosen.isNotEmpty()) { Text(if (before.isEmpty()) "Turn on" else "Save") } },
        dismissButton = { TextButton(actions.closeFolders) { Text("Cancel") } },
    )
}
