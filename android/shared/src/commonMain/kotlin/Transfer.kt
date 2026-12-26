package com.seanti.gphotosfreer

import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

enum class Step(val text: String) {
    Waiting("Waiting"), Reading("Reading"), Preparing("Waiting for Google to prepare it"), Downloading("Downloading"), Uploading("Uploading"), Checking("Checking it's free"),
    Done("Free copy saved"), AlreadyThere("Already in Google Photos"), InTrash("In your Google Photos Trash"), Failed("Skipped"),
}

data class FileProgress(val name: String, val size: Long, val handled: Long, val step: Step, val why: String? = null)

/** A snapshot of an upload or move, for the progress card. Speed is bytes a second. */
data class Transfer(val files: List<FileProgress>, val handled: Long, val total: Long, val speed: Long, val seconds: Long) {
    val fraction get() = if (total > 0) (handled.toDouble() / total).coerceIn(0.0, 1.0).toFloat() else 0f
    val finished get() = files.count { it.step >= Step.Done }

    /** Unknown until enough has moved: small files at the start are slow and make it look like hours. */
    val secondsLeft: Long? get() = if (speed > 0 && seconds >= 3 && handled >= minOf(total / 30, 20_000_000)) (total - handled).coerceAtLeast(0) / speed else null
}

/** Counts bytes while files move. Moving an old item downloads and uploads it, so it has two [passes]. */
class Tracker(files: List<Pair<String, Long>>, private val passes: Int = 1) {
    class Row(val name: String, @Volatile var size: Long) {
        @Volatile var step = Step.Waiting
        @Volatile var bytes = 0L // changed from network threads
        var earlier = 0L         // bytes of the passes before this one
        var why: String? = null  // it was skipped
    }

    val rows = files.map { (name, size) -> Row(name, size) }
    private val start = TimeSource.Monotonic.markNow()
    private val samples = ArrayDeque<Pair<Long, Long>>()

    fun snapshot(now: Long = start.elapsedNow().inWholeMilliseconds): Transfer {
        val files = rows.map { r ->
            val whole = r.size * passes
            FileProgress(r.name, r.size, if (r.step >= Step.Checking) whole else (r.earlier + r.bytes).coerceAtMost(whole), r.step, r.why)
        }
        // Files that were skipped or already there didn't really move, so they don't count as speed.
        val moved = rows.sumOf { it.earlier + it.bytes }
        samples.addLast(now to moved)
        while (samples.size > 2 && now - samples.first().first > 8_000) samples.removeFirst()
        val (since, before) = samples.first()
        val speed = if (now > since) ((moved - before) * 1000 / (now - since)).coerceAtLeast(0) else 0
        return Transfer(files, files.sumOf { it.handled }, files.sumOf { it.size * passes }, speed, now / 1000)
    }
}

fun timeText(seconds: Long): String = when {
    seconds < 50 -> "less than a minute"
    seconds < 3570 -> ((seconds + 30) / 60).let { if (it == 1L) "about 1 minute" else "about $it minutes" }
    else -> "about ${(seconds + 1800) / 3600} h"
}
