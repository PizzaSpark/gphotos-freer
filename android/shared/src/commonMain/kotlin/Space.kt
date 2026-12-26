package com.seanti.gphotosfreer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Old items that use storage, in three steps: find them, copy them for free, then trash the old ones. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SpaceScreen(state: HomeState, actions: Actions, onScreen: (Screen) -> Unit) = Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
    val found = state.found
    val moved = state.moved
    val left = state.left
    val next = state.next
    val rest = sizeText(next.sumOf { it.size })
    val all = next.size == left.size
    val nothing = if (found != null) found.isEmpty() else state.storage?.photos == 0L
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp), Arrangement.spacedBy(20.dp)) {
        Box(Modifier.padding(top = 8.dp)) { BackButton { onScreen(Screen.Home) } }
        Heading(
            when {
                nothing -> "Nothing to free up"
                found == null -> "Free up space"
                else -> "${sizeText(found.sumOf { it.spaceTaken })} to free up"
            },
            when {
                nothing -> "Google Photos uses none of your storage."
                found == null -> state.storage?.let { "Google Photos uses ${sizeText(it.photos)} of your storage. Swap those photos and videos for free copies in the same quality." }
                    ?: "Swap old photos and videos that use your storage for free copies in the same quality."
                else -> "${itemCount(found.size)} in Google Photos ${if (found.size == 1) "uses" else "use"} your storage."
            },
        )
        StatusCard(state.status, actions)
        if (nothing) Box(Modifier.fillMaxWidth().padding(top = 64.dp), Alignment.Center) {
            Badge(Glyph.Check, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, 200.dp)
        }
        if (!nothing) Panel {
            StepRow(1, "Find", if (found == null) "See what uses your storage." else "Found ${itemCount(found.size)}.", done = found != null, now = found == null)
            StepRow(2, "Copy", if (moved.isEmpty()) "The app downloads $rest and uploads it again for free. Use Wi-Fi, and charge the phone if it's a lot." else listOfNotNull("${itemCount(moved.size)} copied for free.", "${left.size} to go.".takeIf { left.isNotEmpty() }, "${state.skipped.size} couldn't be copied.".takeIf { state.skipped.isNotEmpty() }).joinToString(" "),
                done = found != null && left.isEmpty() && moved.isNotEmpty(), now = found != null && moved.isEmpty())
            StepRow(3, "Review", "Look at the free copies, then move the old ones to Trash. You can restore them for 60 days.", done = false, now = moved.isNotEmpty())
        }
        if (found != null && (left.isNotEmpty() || state.skipped.isNotEmpty())) OptionsPanel(state, actions.setOptions)
        if (!nothing) Text("The free copies keep their date, quality, albums and favorites, but not edits or shared albums.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    BottomBar {
        when {
            nothing || found == null -> BigButton(if (nothing) "Look anyway" else "Find what uses storage", !state.busy, actions.scan)
            moved.isNotEmpty() -> {
                BigButton("Review ${itemCount(moved.size)}", !state.busy) { onScreen(Screen.Review) }
                if (next.isNotEmpty()) TextButton(actions.move, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !state.busy) { Text(if (all) "Copy the rest first ($rest)" else "Copy $rest more first") }
                else if (state.skipped.isNotEmpty()) TextButton(actions.scan, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Look again") }
            }
            else -> {
                BigButton("Copy $rest for free", !state.busy && next.isNotEmpty(), actions.move)
                TextButton(actions.scan, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Look again") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StepRow(number: Int, title: String, text: String, done: Boolean, now: Boolean) = Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(36.dp).clip(CircleShape).background(if (done || now) colors.primary else colors.surface), Alignment.Center) {
        if (done) Draw(Glyph.Check, colors.onPrimary, 20.dp)
        else Text("$number", color = if (now) colors.onPrimary else colors.onSurfaceVariant, style = MaterialTheme.typography.titleMediumEmphasized)
    }
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMediumEmphasized)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}

/** Closed at first: the choices already made suit most people. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OptionsPanel(state: HomeState, onChange: (Options) -> Unit) {
    val startOpen = LocalDetailsOpen.current
    var open by rememberSaveable { mutableStateOf(startOpen) }
    val options = state.options
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Panel {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Close options" else "Open options") { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Options", style = MaterialTheme.typography.titleMediumEmphasized)
                Text(listOfNotNull(options.what.text, options.limitGb?.let { "up to $it GB" }, "${options.atOnce ?: state.advice.atOnce} at once").joinToString(", "), style = MaterialTheme.typography.bodyMedium, color = quiet)
            }
            Draw(if (open) Glyph.Up else Glyph.Down, quiet)
        }
        if (open) {
            Choices("What to copy", What.entries, options.what, { it.text }) { onChange(options.copy(what = it)) }
            Choices("How much this time", Options.LIMITS, options.limitGb, { if (it == null) "Everything" else "$it GB" }) { onChange(options.copy(limitGb = it)) }
            AtOnce(state, onChange)
            if (state.skipped.isNotEmpty()) {
                Text("Why some were skipped", style = MaterialTheme.typography.titleSmall)
                state.skipped.values.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5).forEach { (why, n) ->
                    Text("$n: $why", style = MaterialTheme.typography.bodyMedium, color = quiet)
                }
            }
        }
    }
}

@Composable
internal fun <T> Choices(title: String, all: List<T>, chosen: T, text: (T) -> String, onPick: (T) -> Unit) = Column {
    Text(title, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { FilterChip(it == chosen, { onPick(it) }, { Text(text(it)) }) }
    }
}

/** The last look before the old copies go to Trash. Shows the new copies as Google has them, not the old ones. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ReviewScreen(state: HomeState, actions: Actions, onScreen: (Screen) -> Unit) = Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
    val moved = state.moved
    var opened by remember { mutableStateOf<Moved?>(null) }
    LazyVerticalGrid(
        GridCells.Adaptive(100.dp), Modifier.weight(1f), contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(bottom = 4.dp), Arrangement.spacedBy(12.dp)) {
                BackButton { onScreen(Screen.Space) }
                Heading("Check the new copies", "These are the free copies in Google Photos. Tap one to see it bigger. If they look right, move the old ones to Trash.")
            }
        }
        items(moved, key = { it.old.mediaKey }) { item ->
            Column(Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClickLabel = "See it bigger") { opened = item }, Arrangement.spacedBy(2.dp)) {
                Cover(item.newKey, { actions.preview(it, false) }, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)))
                Text(item.old.name, Modifier.padding(start = 6.dp, top = 4.dp, end = 6.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sizeText(item.old.spaceTaken), Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    BottomBar {
        val shared = moved.count { it.shared }
        if (shared > 0) Text("$shared of these ${if (shared == 1) "is in a shared album. The new copy won't be added there" else "are in shared albums. The new copies won't be added there"}, because other people would see it.",
            style = MaterialTheme.typography.bodyMedium)
        Text("Frees up ${sizeText(moved.sumOf { it.old.spaceTaken })}. You can restore the old copies from Trash for 60 days.", style = MaterialTheme.typography.bodyMedium)
        BigButton("Move ${if (moved.size == 1) "1 old copy" else "${moved.size} old copies"} to Trash", moved.isNotEmpty() && !state.busy) { onScreen(Screen.Space); actions.trash(moved) }
    }
    opened?.let { Bigger(it, actions) { opened = null } }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Bigger(item: Moved, actions: Actions, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
    var loading by remember { mutableStateOf(true) }
    val picture by produceState<ImageBitmap?>(null, item) { value = actions.preview(item.newKey, true); loading = false }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
            BackButton(onClose)
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                val shown = picture
                when {
                    shown != null -> Image(shown, item.old.name, Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)), contentScale = ContentScale.Fit)
                    loading -> LoadingIndicator()
                    else -> Text("No picture yet. Google may still be preparing it.", textAlign = TextAlign.Center)
                }
            }
            Text(item.old.name, style = MaterialTheme.typography.titleMediumEmphasized)
            Text(
                "${sizeText(item.old.size)}, original quality, uses none of your storage." + if (item.old.isVideo) " This is a still from the video." else "",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
