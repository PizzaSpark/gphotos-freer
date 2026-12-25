package com.seanti.gphotosfreer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val DriveBlue = Color(0xFF4285F4)
private val GmailRed = Color(0xFFEA4335)
private val PhotosYellow = Color(0xFFFBBC04)

@Composable
internal fun ColumnScope.Home(state: HomeState, email: String, actions: Actions, onAdd: () -> Unit) {
    AccountRow(state, email, actions, onAdd)
    StatusCard(state.status, actions)
    if ((state.status as? Status.Working)?.transfer != null) return // one thing at a time while files move
    state.update?.let { UpdateCard(it, actions.getUpdate) }
    if (state.batteryLimited) BatteryCard(actions.openBattery)
    StorageCard(state, actions.refresh)
    BigButton("Upload photos and videos", !state.busy, actions.pick)
    BackupCard(state, actions)
    SpaceCard(state, actions)
    FreeCard(state, actions.checkFree)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AccountRow(state: HomeState, email: String, actions: Actions, onAdd: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        Row(
            Modifier.fillMaxWidth().clip(CircleShape).clickable(enabled = !state.busy, onClickLabel = "Switch account") { open = true }.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Picture(state, email, 48.dp)
            Column(Modifier.weight(1f)) {
                Text(email.substringBefore('@'), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Tap to switch account", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        DropdownMenu(open, { open = false }) {
            state.emails.filter { it != email }.forEach { other ->
                DropdownMenuItem({ Text(other) }, { open = false; actions.switchTo(other) }, leadingIcon = { Picture(state, other, 32.dp) })
            }
            DropdownMenuItem({ Text("Add another account") }, { open = false; onAdd() })
            HorizontalDivider()
            DropdownMenuItem({ Text("Sign out of this account") }, { open = false; actions.signOut() })
        }
    }
}

/** The Google profile picture, or the first letter if there isn't one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Picture(state: HomeState, email: String, size: Dp) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(size).clip(MaterialShapes.Cookie9Sided.toShape()).background(colors.primary), Alignment.Center) {
        val picture = state.pictures[email]
        if (picture != null) Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(email.take(1).uppercase(), color = colors.onPrimary, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}

@Composable
internal fun Panel(color: Color = MaterialTheme.colorScheme.surfaceContainerHighest, content: @Composable ColumnScope.() -> Unit) =
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(28.dp), color) {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(10.dp), content = content)
    }

/** What Google Photos uses comes first, since that's what this app can change. More shows the whole account. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StorageCard(state: HomeState, onRefresh: () -> Unit) = Panel {
    val startOpen = LocalDetailsOpen.current
    var more by rememberSaveable { mutableStateOf(startOpen) }
    val storage = state.storage
    val colors = MaterialTheme.colorScheme
    Text("Google Photos is using", style = MaterialTheme.typography.titleMediumEmphasized)
    Text(storage?.let { sizeText(it.photos) } ?: "...", style = MaterialTheme.typography.displaySmallEmphasized, fontWeight = FontWeight.Bold)
    if (storage != null) {
        Text(if (storage.photos == 0L) "None of your Google storage." else "of your ${sizeText(storage.total)} Google storage.", color = colors.onSurfaceVariant)
        AnimatedVisibility(more) { Everything(storage) }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        TextButton({ more = !more }, ButtonDefaults.shapes(), enabled = storage != null) { Text(if (more) "Less" else "More") }
        TextButton(onRefresh, ButtonDefaults.shapes(), enabled = !state.busy && !state.refreshing) { Text(if (state.refreshing) "Updating..." else "Refresh") }
    }
}

@Composable
private fun Everything(storage: Storage) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    val colors = MaterialTheme.colorScheme
    val parts = listOf(Triple("Google Photos", storage.photos, PhotosYellow), Triple("Google Drive", storage.drive, DriveBlue), Triple("Gmail", storage.gmail, GmailRed))
    val percent = storage.used * 100 / storage.total.coerceAtLeast(1)
    Text("Whole account: ${sizeText(storage.used)} used, $percent% full")
    Row(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(colors.surface), Arrangement.spacedBy(2.dp)) {
        val total = storage.total.coerceAtLeast(1).toFloat()
        // Tiny amounts still get a sliver, so every color can be seen.
        val shares = parts.filter { it.second > 0 }.map { (it.second / total).coerceAtLeast(.01f) to it.third }
        shares.forEach { (share, color) -> Box(Modifier.weight(share).fillMaxHeight().background(color)) }
        val left = 1f - shares.sumOf { it.first.toDouble() }.toFloat()
        if (left > 0) Spacer(Modifier.weight(left))
    }
    parts.forEach { (name, bytes, color) ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
            Text(name, Modifier.weight(1f))
            Text(sizeText(bytes), color = colors.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FreeCard(state: HomeState, onCheck: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (title, text) = when (state.check) {
        FreeCheck.Free -> "Uploads are free" to "Google confirmed it with a tiny test picture."
        FreeCheck.NotFree -> "Uploads aren't free" to "Google counted the test picture, so uploading is paused."
        FreeCheck.Checking -> "Checking..." to "Uploading a tiny test picture."
        FreeCheck.Unknown -> "Still free?" to "The app checks this by itself before it uploads."
    }
    Panel(when (state.check) {
        FreeCheck.Free -> colors.primaryContainer
        FreeCheck.NotFree -> colors.errorContainer
        else -> colors.surfaceContainerHighest
    }) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLargeEmphasized)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            FilledTonalButton(onCheck, ButtonDefaults.shapes(), enabled = !state.busy) { Text("Check") }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun UpdateCard(update: Update, onGet: (Update) -> Unit) = Panel(MaterialTheme.colorScheme.tertiaryContainer) {
    Text("Update available", style = MaterialTheme.typography.titleLargeEmphasized)
    Text("Version ${update.version} is out. Download it, then open the file to install. Your sign-ins stay.", style = MaterialTheme.typography.bodyMedium)
    FilledTonalButton({ onGet(update) }, ButtonDefaults.shapes(), Modifier.fillMaxWidth()) { Text("Download update") }
}

/** Stays until the phone lets the app work in the background. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BatteryCard(onOpen: () -> Unit) = Panel(MaterialTheme.colorScheme.tertiaryContainer) {
    Text("Let uploads finish", style = MaterialTheme.typography.titleLargeEmphasized)
    Text("Your phone may stop big uploads and automatic backup to save battery. Tap the button, then pick No restrictions or Allow.",
        style = MaterialTheme.typography.bodyMedium)
    FilledTonalButton(onOpen, ButtonDefaults.shapes(), Modifier.fillMaxWidth()) { Text("Open battery setting") }
}

/** Old items that use storage: find them, copy them for free, then trash the old ones. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SpaceCard(state: HomeState, actions: Actions) = Panel {
    var reviewing by remember { mutableStateOf(false) }
    val found = state.found
    val left = found.orEmpty().size - state.moved.size
    Text("Free up space", style = MaterialTheme.typography.titleLargeEmphasized)
    Text(
        when {
            found == null -> "Find old photos and videos that use your storage, and swap them for free copies."
            found.isEmpty() -> "Nothing in Google Photos uses your storage."
            else -> "${found.size} items use ${sizeText(found.sumOf { it.spaceTaken })}. The app moves about 500 MB at a time, so use Wi-Fi."
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    if (state.moved.isNotEmpty()) BigButton(if (state.moved.size == 1) "Review 1 old copy" else "Review ${state.moved.size} old copies", !state.busy) { reviewing = true }
    if (found != null && left > 0) {
        FilledTonalButton(actions.move, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Copy the next round for free") }
    }
    TextButton(actions.scan, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !state.busy) {
        Text(if (found == null) "Find what takes up space" else "Look again")
    }
    if (reviewing) Review(state.moved, actions.openPhoto, onClose = { reviewing = false }) { reviewing = false; actions.trash(state.moved) }
}

@Composable
private fun Review(moved: List<Moved>, onOpen: (String) -> Unit, onClose: () -> Unit, onTrash: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(if (moved.size == 1) "Move 1 old copy to Trash?" else "Move ${moved.size} old copies to Trash?") },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Their free copies are in Google Photos. The new copies aren't in your albums or favorites. You can restore the old ones from Trash for 60 days.")
            LazyColumn(Modifier.heightIn(max = 280.dp)) {
                items(moved, key = { it.old.mediaKey }) { item ->
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open the new copy") { onOpen(item.newKey) }.padding(vertical = 8.dp),
                        Arrangement.spacedBy(8.dp)) {
                        Text(item.old.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(sizeText(item.old.spaceTaken), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    },
    confirmButton = { TextButton(onTrash) { Text("Move to Trash") } },
    dismissButton = { TextButton(onClose) { Text("Not now") } },
)
