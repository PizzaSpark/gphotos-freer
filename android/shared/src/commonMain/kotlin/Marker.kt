package com.seanti.gphotosfreer

/**
 * Bytes to add at [position], so Google sees a new file instead of skipping a duplicate.
 * [head] replaces the first bytes of the file, for formats that write their own length there.
 */
class Marker(val position: Long, val bytes: ByteArray, val head: ByteArray = ByteArray(0))

private const val NOTE = "photos-freer"

/**
 * A small note that fits the file's own format and leaves the picture or video untouched, or null for
 * files where adding one could break something. It's always the same, so repeating a move can't make extra copies.
 */
fun markerFor(size: Long, read: (offset: Long, count: Int) -> ByteArray): Marker? {
    val start = read(0, 12)
    if (start.size < 12) return null
    return when {
        start.u16(0) == 0xFFD8 -> jpeg(read)
        start.u32(0) == 0x89504E47L -> Marker(33, pngChunk("tEXt", "Comment\u0000$NOTE".encodeToByteArray())) // after the header chunk
        // A comment right before the end mark.
        start.type(0) == "GIF8" && read(size - 1, 1).contentEquals(byteArrayOf(0x3B)) ->
            Marker(size - 1, byteArrayOf(0x21, 0xFE.toByte(), NOTE.length.toByte()) + NOTE.encodeToByteArray() + 0)
        start.type(0) == "RIFF" && start.type(8) == "WEBP" -> webp(size, start)
        // TIFF, and the RAW photos built on it (DNG, CR2, NEF, ARW): everything is found by position, so more at the end is ignored.
        start.u32(0) == 0x49492A00L || start.u32(0) == 0x4D4D002AL -> Marker(size, NOTE.encodeToByteArray())
        start.type(4) in setOf("ftyp", "moov", "mdat", "wide", "free", "skip") -> boxes(size, read)
        else -> null
    }
}

/** A comment after the camera details. Offsets inside later parts (HDR, motion photos) still line up. */
private fun jpeg(read: (Long, Int) -> ByteArray): Marker? {
    var at = 2L
    while (true) {
        val head = read(at, 10)
        if (head.size < 10 || head[0] != 0xFF.toByte()) return null
        val isCameraDetails = head.u16(0) == 0xFFE0 || (head.u16(0) == 0xFFE1 && head.type(4) == "Exif")
        if (!isCameraDetails) break
        at += 2 + head.u16(2)
    }
    val text = NOTE.encodeToByteArray()
    return Marker(at, byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, (text.size + 2).toByte()) + text)
}

/** MP4, MOV and HEIC are lists of boxes: add a "free" one, which players ignore, at the end. */
private fun boxes(size: Long, read: (Long, Int) -> ByteArray): Marker? {
    var at = 0L
    while (at < size) {
        val head = read(at, 16)
        if (head.size < 8) return null
        // A motion photo finds its video by counting from the end, so the note goes before the video.
        if (head.type(4) == "mpvd") return Marker(at, freeBox())
        val length = when (val short = head.u32(0)) {
            0L -> return null // this box runs to the end of the file, so nothing can follow it
            1L -> if (head.size < 16) return null else (head.u32(8) shl 32) or head.u32(12)
            else -> short
        }
        if (length < 8) return null
        at += length
    }
    if (at != size) return null
    return Marker(size, freeBox())
}

private fun freeBox() = byteArrayOf(0, 0, 0, (NOTE.length + 8).toByte()) + "free".encodeToByteArray() + NOTE.encodeToByteArray()

/** One more part at the end, which viewers skip because they don't know it. The file's own length has to include it. */
private fun webp(size: Long, start: ByteArray): Marker? {
    fun length(n: Long) = ByteArray(4) { (n shr (8 * it)).toByte() }
    val inside = (0..3).fold(0L) { n, i -> n or ((start[4 + i].toLong() and 0xFF) shl (8 * i)) }
    if (inside + 8 != size || inside % 2 != 0L) return null
    val part = "NOTE".encodeToByteArray() + length(NOTE.length.toLong()) + NOTE.encodeToByteArray() // an even length, as WebP wants
    return Marker(size, part, start.copyOf(4) + length(inside + part.size))
}

private val VIDEO_BRANDS = setOf("mp42", "mp41", "isom", "iso2", "iso4", "iso5", "iso6", "avc1", "qt  ", "M4V ", "3gp4", "3gp5", "MSNV")

/**
 * Whether a photo has its video inside the same file, like the motion photos of Pixel and Samsung phones. An iPhone's
 * Live Photo doesn't: its video is a second file. [read] gives the next bytes of the file, or none at its end.
 */
fun hasVideoInside(read: () -> ByteArray): Boolean {
    var at = 0L // where [window] starts in the file
    var window = ByteArray(0)
    while (true) {
        val more = read()
        if (more.isEmpty()) return false
        window += more
        for (i in 0..window.size - 8) { // a video starts with a "ftyp" box; so does a HEIC photo, but only at 4
            if (window[i] == 'f'.code.toByte() && at + i > 4 && window.type(i) == "ftyp" && window.type(i + 4) in VIDEO_BRANDS) return true
        }
        val keep = minOf(7, window.size)
        at += window.size - keep
        window = window.copyOfRange(window.size - keep, window.size)
    }
}

private fun ByteArray.u16(at: Int) = ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)
private fun ByteArray.u32(at: Int) = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
private fun ByteArray.type(at: Int) = CharArray(4) { (this[at + it].toInt() and 0xFF).toChar() }.concatToString()
