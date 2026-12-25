package com.seanti.gphotosfreer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The main thing on the first screen: whether this phone is backed up. Each account has its own folders. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackupCard(state: HomeState, actions: Actions) {
    val colors = MaterialTheme.colorScheme
    val backup = state.backup
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(36.dp), colors.primaryContainer) {
        Column(Modifier.padding(24.dp), Arrangement.spacedBy(16.dp)) {
            if (backup == null) Badge(Glyph.Upload, colors.primary, colors.onPrimary, 64.dp) else Covers(backup, actions)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (backup == null) "Turn on free backup" else "Backup is on", style = MaterialTheme.typography.headlineMediumEmphasized, fontWeight = FontWeight.Bold)
                Text(
                    if (backup == null) "New photos and videos upload by themselves in original quality, using none of your storage."
                    else backup.folders.values.joinToString(),
                    style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                if (backup != null) Text(backup.lastRun?.let { "Last checked $it" } ?: "Starts when you're on Wi-Fi", style = MaterialTheme.typography.bodyMedium)
            }
            if (backup == null) {
                BigButton("Choose folders", !state.busy, actions.chooseFolders)
                Text("First turn off backup in the Google Photos app, or it can use your storage.", style = MaterialTheme.typography.bodySmall)
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { BigButton("Back up now", !state.busy, actions.backUp) }
                TextButton(actions.chooseFolders, ButtonDefaults.shapes(), Modifier.heightIn(min = ButtonDefaults.MediumContainerHeight), enabled = !state.busy) {
                    Text("Folders", color = colors.onPrimaryContainer, style = MaterialTheme.typography.titleMediumEmphasized)
                }
            }
        }
    }
}

/** The newest picture of each chosen folder. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Covers(backup: BackupSettings, actions: Actions) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    val ids = backup.folders.keys.toList()
    val shown = if (ids.size > 4) 3 else ids.size
    ids.take(shown).forEach { Cover(it, actions.cover, Modifier.size(64.dp).clip(shape)) }
    if (ids.size > shown) Box(Modifier.size(64.dp).clip(shape).background(colors.primary), Alignment.Center) {
        Text("+${ids.size - shown}", color = colors.onPrimary, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}
