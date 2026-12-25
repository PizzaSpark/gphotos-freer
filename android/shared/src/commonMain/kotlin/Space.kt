package com.seanti.gphotosfreer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Old items that use storage, in three steps: find them, copy them for free, then trash the old ones. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SpaceScreen(state: HomeState, actions: Actions, onScreen: (Screen) -> Unit) = Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
    val found = state.found
    val moved = state.moved
    val left = found.orEmpty().size - moved.size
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
            StepRow(2, "Copy", if (moved.isEmpty()) "The app downloads each one and uploads it again for free, about 500 MB at a time. Use Wi-Fi." else "${itemCount(moved.size)} copied for free." + if (left > 0) " $left to go." else "",
                done = found != null && left == 0 && moved.isNotEmpty(), now = found != null && moved.isEmpty())
            StepRow(3, "Review", "Look at the free copies, then move the old ones to Trash. You can restore them for 60 days.", done = false, now = moved.isNotEmpty())
        }
        if (!nothing) Text("The free copies keep their date and quality, but not their albums, favorites or edits.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    BottomBar {
        when {
            nothing || found == null -> BigButton(if (nothing) "Look anyway" else "Find what uses storage", !state.busy, actions.scan)
            moved.isNotEmpty() -> {
                BigButton("Review ${itemCount(moved.size)}", !state.busy) { onScreen(Screen.Review) }
                if (left > 0) TextButton(actions.move, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Copy more first") }
            }
            else -> {
                BigButton(if (found.sumOf { it.size } > 500_000_000) "Copy the first 500 MB" else "Copy for free", !state.busy, actions.move)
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

/** The last look before the old copies go to Trash. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ReviewScreen(state: HomeState, actions: Actions, onScreen: (Screen) -> Unit) = Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
    val moved = state.moved
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp, 8.dp, 20.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            Column(Modifier.padding(bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
                BackButton { onScreen(Screen.Space) }
                Heading("Check the new copies", "Tap any of them to open its free copy in Google Photos. If they look right, move the old ones to Trash.")
            }
        }
        items(moved, key = { it.old.mediaKey }) { item ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHighest)
                    .clickable(onClickLabel = "Open the free copy") { actions.openPhoto(item.newKey) }.padding(16.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Text(item.old.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sizeText(item.old.spaceTaken), color = colors.onSurfaceVariant)
            }
        }
    }
    BottomBar {
        Text("Frees up ${sizeText(moved.sumOf { it.old.spaceTaken })}. You can restore the old copies from Trash for 60 days.", style = MaterialTheme.typography.bodyMedium)
        BigButton("Move ${if (moved.size == 1) "1 old copy" else "${moved.size} old copies"} to Trash", moved.isNotEmpty() && !state.busy) { onScreen(Screen.Space); actions.trash(moved) }
    }
}
