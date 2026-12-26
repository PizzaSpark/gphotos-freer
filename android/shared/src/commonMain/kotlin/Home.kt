package com.seanti.gphotosfreer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
internal fun ColumnScope.Home(state: HomeState, email: String, actions: Actions, onScreen: (Screen) -> Unit) {
    AccountRow(state, email, actions, { onScreen(Screen.Settings) }) { onScreen(Screen.AddAccount) }
    StatusCard(state.status, actions)
    state.update?.let { UpdateCard(it, actions.getUpdate) }
    if (state.batteryLimited && state.backup != null) BatteryCard(actions.openBattery)
    BackupCard(state, actions)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) {
            var open by remember { mutableStateOf(false) }
            Tile(Glyph.Plus, "Upload", "Photos, videos or whole folders", !state.busy, Modifier.fillMaxWidth()) { open = true }
            DropdownMenu(open, { open = false }, shape = RoundedCornerShape(20.dp)) {
                DropdownMenuItem({ Text("Pick photos and videos") }, { open = false; actions.pick() })
                DropdownMenuItem({ Text("Upload whole folders") }, { open = false; actions.pickFolders() })
            }
        }
        val photos = state.storage?.photos
        Tile(Glyph.Swap, "Free up space", when {
            state.moved.isNotEmpty() -> "${itemCount(state.moved.size)} to review"
            photos == null -> "Swap old photos for free copies"
            photos == 0L -> "Google Photos uses no storage"
            else -> "Google Photos uses ${sizeText(photos)}"
        }, true, Modifier.weight(1f)) { onScreen(Screen.Space) }
    }
    StorageCard(state, actions)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AccountRow(state: HomeState, email: String, actions: Actions, onSettings: () -> Unit, onAdd: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(CircleShape).clickable(enabled = !state.busy, onClickLabel = "Switch account") { open = true }.padding(start = 8.dp, top = 4.dp, end = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Photos Freer", style = MaterialTheme.typography.titleLargeEmphasized, fontWeight = FontWeight.Bold)
            Text(email, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            Picture(state, email, 52.dp)
            DropdownMenu(open, { open = false }, shape = RoundedCornerShape(20.dp)) {
                state.emails.filter { it != email }.forEach { other ->
                    DropdownMenuItem({ Text(other) }, { open = false; actions.switchTo(other) }, leadingIcon = { Picture(state, other, 32.dp) })
                }
                DropdownMenuItem({ Text("Add another account") }, { open = false; onAdd() })
                HorizontalDivider()
                DropdownMenuItem({ Text("Settings") }, { open = false; onSettings() })
                DropdownMenuItem({ Text("Sign out of this account") }, { open = false; actions.signOut() })
            }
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Tile(glyph: Glyph, title: String, text: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick, modifier.fillMaxHeight(), enabled, RoundedCornerShape(28.dp), colors.surfaceContainerHighest) {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(4.dp)) {
            Badge(glyph, colors.secondaryContainer, colors.onSecondaryContainer)
            Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMediumEmphasized, fontWeight = FontWeight.Bold)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

/** What Google Photos uses comes first, since that's what this app can change. A tap shows the whole account. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StorageCard(state: HomeState, actions: Actions) {
    val startOpen = LocalDetailsOpen.current
    var more by rememberSaveable { mutableStateOf(startOpen) }
    val storage = state.storage
    val colors = MaterialTheme.colorScheme
    Surface({ more = !more }, Modifier.fillMaxWidth(), storage != null, RoundedCornerShape(28.dp), colors.surfaceContainerHighest) {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(storage?.let { "Google Photos uses ${sizeText(it.photos)}" } ?: "Reading your storage...", style = MaterialTheme.typography.titleMediumEmphasized, fontWeight = FontWeight.Bold)
                    if (storage != null) Text("Account ${storage.used * 100 / storage.total.coerceAtLeast(1)}% full, ${sizeText(storage.used)} of ${sizeText(storage.total)}",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (storage != null) Draw(if (more) Glyph.Up else Glyph.Down, colors.onSurfaceVariant)
            }
            if (storage != null) Bar(storage)
            AnimatedVisibility(more && storage != null) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    storage?.parts()?.forEach { (name, bytes, color) ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                            Text(name, Modifier.weight(1f))
                            Text(sizeText(bytes), color = colors.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider()
                    FreeRow(state, actions.checkFree)
                    TextButton(actions.refresh, ButtonDefaults.shapes(), Modifier.align(Alignment.End), enabled = !state.busy && !state.refreshing) {
                        Text(if (state.refreshing) "Updating..." else "Refresh")
                    }
                }
            }
        }
    }
}

private fun Storage.parts() = listOf(Triple("Google Photos", photos, PhotosYellow), Triple("Google Drive", drive, DriveBlue), Triple("Gmail", gmail, GmailRed))

@Composable
private fun Bar(storage: Storage) = Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface), Arrangement.spacedBy(2.dp)) {
    val total = storage.total.coerceAtLeast(1).toFloat()
    // Tiny amounts still get a sliver, so every color can be seen.
    val shares = storage.parts().filter { it.second > 0 }.map { (it.second / total).coerceAtLeast(.015f) to it.third }
    shares.forEach { (share, color) -> Box(Modifier.weight(share).fillMaxHeight().background(color)) }
    val left = 1f - shares.sumOf { it.first.toDouble() }.toFloat()
    if (left > 0) Spacer(Modifier.weight(left))
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FreeRow(state: HomeState, onCheck: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (title, text) = when (state.check) {
        FreeCheck.Free -> "Uploads are free" to "Google confirmed it with a tiny test picture."
        FreeCheck.NotFree -> "Uploads aren't free" to "Google counted the test picture, so uploading is paused."
        FreeCheck.Checking -> "Checking..." to "Uploading a tiny test picture."
        FreeCheck.Unknown -> "Are uploads still free?" to "The app checks this by itself before it uploads."
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMediumEmphasized, color = if (state.check == FreeCheck.NotFree) colors.error else colors.onSurface)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        FilledTonalButton(onCheck, ButtonDefaults.shapes(), enabled = !state.busy) { Text("Check") }
    }
}

/** Something the user should do. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Notice(glyph: Glyph, title: String, text: String, button: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Panel(colors.tertiaryContainer) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(glyph, colors.onTertiaryContainer, colors.tertiaryContainer, 44.dp)
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMediumEmphasized, fontWeight = FontWeight.Bold)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
        FilledTonalButton(onClick, ButtonDefaults.shapes(), Modifier.fillMaxWidth()) { Text(button) }
    }
}

@Composable
internal fun UpdateCard(update: Update, onGet: (Update) -> Unit) =
    Notice(Glyph.Down, "Version ${update.version} is out", "Download it, then open the file to install. Your sign-ins stay.", "Download update") { onGet(update) }

/** Stays until the phone lets the app work in the background. */
@Composable
private fun BatteryCard(onOpen: () -> Unit) =
    Notice(Glyph.Alert, "Your phone may stop backups", "It does that to save battery. Tap the button, then pick No restrictions or Allow.", "Open battery setting", onOpen)
