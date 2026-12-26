package com.seanti.gphotosfreer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
        is Status.Working -> Panel {
            Text(status.text, style = MaterialTheme.typography.titleMediumEmphasized)
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
        is Status.Done -> Result(Glyph.Check, status.title, status.text, colors.secondaryContainer, colors.onSecondaryContainer, actions.dismiss)
        is Status.Problem -> Result(Glyph.Alert, "Something went wrong", status.text, colors.errorContainer, colors.onErrorContainer, actions.dismiss)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Result(glyph: Glyph, title: String, text: String, color: Color, on: Color, onDismiss: () -> Unit) = Panel(color) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(glyph, on, color)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmallEmphasized, fontWeight = FontWeight.Bold)
    }
    Text(text, style = MaterialTheme.typography.bodyLarge)
    TextButton(onDismiss, ButtonDefaults.shapes(), Modifier.align(Alignment.End)) { Text("OK", color = on) }
}

/** Fills the screen while files move: one big circle for everyone, and Details for what's behind it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TransferScreen(title: String, transfer: Transfer, onStop: () -> Unit) = Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
    val startOpen = LocalDetailsOpen.current
    var details by rememberSaveable { mutableStateOf(startOpen) }
    val colors = MaterialTheme.colorScheme
    val progress by animateFloatAsState(transfer.fraction)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Box(Modifier.padding(top = if (details) 8.dp else 72.dp, bottom = 16.dp).size(if (details) 168.dp else 256.dp), Alignment.Center) {
            val line = with(LocalDensity.current) { Stroke(14.dp.toPx(), cap = StrokeCap.Round) }
            CircularWavyProgressIndicator({ progress }, Modifier.fillMaxSize(), stroke = line, trackStroke = line, wavelength = 40.dp)
            Text("${(transfer.fraction * 100).toInt()}%", fontWeight = FontWeight.Bold,
                style = if (details) MaterialTheme.typography.displaySmallEmphasized else MaterialTheme.typography.displayLargeEmphasized)
        }
        Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(transfer.secondsLeft?.let { "${timeText(it).replaceFirstChar(Char::uppercase)} left" } ?: "Working out how long it takes", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
        AnimatedVisibility(details) {
            Panel {
                Stat("Speed", "${sizeText(transfer.speed)}/s")
                Stat("Moved", "${sizeText(transfer.handled)} of ${sizeText(transfer.total)}")
                Stat("Files finished", "${transfer.finished} of ${transfer.files.size}")
                Stat("Time so far", "${transfer.seconds / 60}:${(transfer.seconds % 60).toString().padStart(2, '0')}")
                HorizontalDivider()
                // What's active first, then what was skipped, what's next, and what's finished.
                val order = transfer.files.sortedBy { if (it.step == Step.Waiting) 2 else if (it.step < Step.Done) 0 else if (it.step == Step.Failed) 1 else 3 }
                order.take(30).forEach { FileRow(it, transfer.total / transfer.files.sumOf { f -> f.size }.coerceAtLeast(1)) }
                if (order.size > 30) Text("and ${order.size - 30} more", color = colors.onSurfaceVariant)
            }
        }
    }
    BottomBar {
        Text("You can leave the app. It keeps going.", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val height = Modifier.weight(1f).heightIn(min = ButtonDefaults.MediumContainerHeight)
            FilledTonalButton({ details = !details }, ButtonDefaults.shapes(), height) { Text(if (details) "Hide details" else "Details", style = MaterialTheme.typography.titleMediumEmphasized) }
            OutlinedButton(onStop, ButtonDefaults.shapes(), height) { Text("Stop", style = MaterialTheme.typography.titleMediumEmphasized) }
        }
    }
}

@Composable
private fun Stat(name: String, value: String) = Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
    Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FileRow(file: FileProgress, passes: Long) = Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(file.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sizeText(file.size), color = quiet)
    }
    Text(file.why?.let { "${file.step.text}: $it" } ?: file.step.text, style = MaterialTheme.typography.bodySmall, color = quiet)
    if (file.step == Step.Downloading || file.step == Step.Uploading) {
        LinearWavyProgressIndicator({ (file.handled.toFloat() / (file.size * passes).coerceAtLeast(1)).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
    }
}
