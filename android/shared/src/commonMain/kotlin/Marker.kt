package com.seanti.gphotosfreer

/** Bytes to add at [position], so Google sees a new file instead of skipping a duplicate. */
class Marker(val position: Long, val bytes: ByteArray)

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
        if (head.type(4) == "mpvd") return null // a motion photo finds its video by counting from the end
        val length = when (val short = head.u32(0)) {
            0L -> return null // this box runs to the end of the file, so nothing can follow it
            1L -> if (head.size < 16) return null else (head.u32(8) shl 32) or head.u32(12)
            else -> short
        }
        if (length < 8) return null
        at += length
    }
    if (at != size) return null
    val text = NOTE.encodeToByteArray()
    return Marker(size, byteArrayOf(0, 0, 0, (text.size + 8).toByte()) + "free".encodeToByteArray() + text)
}

private fun ByteArray.u16(at: Int) = ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)
private fun ByteArray.u32(at: Int) = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
private fun ByteArray.type(at: Int) = CharArray(4) { (this[at + it].toInt() and 0xFF).toChar() }.concatToString()
