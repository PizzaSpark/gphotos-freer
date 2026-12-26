package com.seanti.gphotosfreer

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Full screen: every folder with its newest picture. Tap to choose what [HomeState.email] backs up. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FolderPicker(state: HomeState, folders: List<BackupFolder>, actions: Actions) {
    val once = state.once
    val before = if (once) emptySet() else state.backup?.folders?.keys.orEmpty()
    var chosen by remember { mutableStateOf(before) }
    val others = state.backups.filter { it.email != state.email }
    val colors = MaterialTheme.colorScheme
    val shown = remember(folders) { folders.sortedByDescending { it.id in before } } // the ones already on come first
    val picked = folders.filter { it.id in chosen }
    Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
        LazyVerticalGrid(
            GridCells.Adaptive(150.dp), Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, 20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(12.dp)) {
                    BackButton(actions.closeFolders)
                    Heading(if (once) "Upload folders" else "Choose folders", if (folders.isEmpty()) "There are no photos or videos on this phone yet." else if (once) "Everything in them uploads to ${state.email} once. What's already there is skipped." else "New photos and videos in them back up to ${state.email} by themselves.")
                }
            }
            items(shown, key = { it.id }) { folder ->
                Tile(folder, folder.id in chosen, others.filter { !once && folder.id in it.folders }.map { it.email }, actions.cover) { on ->
                    chosen = if (on) chosen + folder.id else chosen - folder.id
                }
            }
        }
        BottomBar {
            Text(
                if (picked.isEmpty()) "Nothing chosen"
                else "${if (picked.size == 1) "1 folder" else "${picked.size} folders"}, ${itemCount(picked.sumOf { it.count })}, ${sizeText(picked.sumOf { it.bytes })}",
                style = MaterialTheme.typography.titleMediumEmphasized,
            )
            BigButton(if (once) "Upload" else if (before.isEmpty()) "Turn on backup" else "Save", picked.isNotEmpty() && chosen != before) { if (once) actions.uploadFolders(picked) else actions.saveBackup(picked) }
            if (before.isNotEmpty()) TextButton({ actions.saveBackup(emptyList()) }, ButtonDefaults.shapes(), Modifier.fillMaxWidth()) { Text("Turn off backup") }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Tile(folder: BackupFolder, on: Boolean, alsoTo: List<String>, load: suspend (String) -> ImageBitmap?, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val inset by animateDpAsState(if (on) 10.dp else 0.dp)
    Column(
        Modifier.clip(RoundedCornerShape(24.dp, 24.dp, 12.dp, 12.dp)).toggleable(on, role = Role.Checkbox, onValueChange = onChange).padding(bottom = 8.dp),
        Arrangement.spacedBy(2.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp)).background(if (on) colors.primary else colors.surfaceContainerHighest)) {
            Cover(folder.id, load, Modifier.fillMaxSize().padding(inset).clip(RoundedCornerShape(24.dp - inset / 2)))
            if (on) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(36.dp).clip(CircleShape).background(colors.primary), Alignment.Center) {
                Draw(Glyph.Check, colors.onPrimary, 22.dp)
            }
        }
        Text(folder.name, Modifier.padding(start = 6.dp, top = 6.dp), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(itemCount(folder.count) + folder.place?.let { " in $it" }.orEmpty(), Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        alsoTo.forEach { Text("Also goes to $it", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall, color = colors.primary) }
    }
}
