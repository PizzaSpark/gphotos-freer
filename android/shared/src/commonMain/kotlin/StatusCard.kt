package com.seanti.gphotosfreer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal val LocalDetailsOpen = compositionLocalOf { false }

/** What's going on, or how it ended. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StatusCard(status: Status, actions: Actions) {
    val colors = MaterialTheme.colorScheme
    when (status) {
        Status.Idle -> {}
        is Status.Working -> if (status.transfer != null) TransferCard(status.text, status.transfer, actions.stop) else Panel {
            Text(status.text, style = MaterialTheme.typography.bodyLarge)
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
        is Status.Done -> Panel(colors.primaryContainer) {
            Text(status.title, style = MaterialTheme.typography.headlineMediumEmphasized, fontWeight = FontWeight.Bold)
            Text(status.text, style = MaterialTheme.typography.bodyLarge)
            TextButton(actions.dismiss, ButtonDefaults.shapes(), Modifier.align(Alignment.End)) { Text("OK") }
        }
        is Status.Problem -> Panel(colors.errorContainer) {
            Text(status.text, style = MaterialTheme.typography.bodyLarge)
            TextButton(actions.dismiss, ButtonDefaults.shapes(), Modifier.align(Alignment.End)) { Text("OK") }
        }
    }
}

/** A simple bar for everyone; Details shows what's happening behind the scenes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TransferCard(title: String, transfer: Transfer, onStop: () -> Unit) = Panel {
    val startOpen = LocalDetailsOpen.current
    var details by rememberSaveable { mutableStateOf(startOpen) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text("${(transfer.fraction * 100).toInt()}%", style = MaterialTheme.typography.displayMediumEmphasized, fontWeight = FontWeight.Bold)
    Text(title, style = MaterialTheme.typography.titleMediumEmphasized)
    LinearWavyProgressIndicator({ transfer.fraction }, Modifier.fillMaxWidth())
    Text(transfer.secondsLeft?.let { "${timeText(it).replaceFirstChar(Char::uppercase)} left. You can leave the app." } ?: "You can leave the app; it keeps going.", color = quiet)
    AnimatedVisibility(details) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("Speed", "${sizeText(transfer.speed)}/s")
            Stat("Moved", "${sizeText(transfer.handled)} of ${sizeText(transfer.total)}")
            Stat("Files finished", "${transfer.finished} of ${transfer.files.size}")
            Stat("Time so far", "${transfer.seconds / 60}:${(transfer.seconds % 60).toString().padStart(2, '0')}")
            // What's active first, then what's next, then what's finished.
            val order = transfer.files.sortedBy { if (it.step == Step.Waiting) 1 else if (it.step < Step.Done) 0 else 2 }
            order.take(30).forEach { FileRow(it, transfer.total / transfer.files.sumOf { f -> f.size }.coerceAtLeast(1)) }
            if (order.size > 30) Text("and ${order.size - 30} more", color = quiet)
        }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        TextButton({ details = !details }, ButtonDefaults.shapes()) { Text(if (details) "Hide details" else "Details") }
        TextButton(onStop, ButtonDefaults.shapes()) { Text("Stop") }
    }
}

@Composable
private fun Stat(name: String, value: String) = Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
    Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FileRow(file: FileProgress, passes: Long) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(file.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sizeText(file.size), color = quiet)
    }
    Text(file.step.text, style = MaterialTheme.typography.bodySmall, color = quiet)
    if (file.step == Step.Downloading || file.step == Step.Uploading) {
        LinearWavyProgressIndicator({ (file.handled.toFloat() / (file.size * passes).coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
    }
}
