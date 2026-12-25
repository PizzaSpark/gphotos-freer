package com.seanti.gphotosfreer

import kotlin.random.Random

/** A tiny unique picture, for checking that uploads are still free. */
fun testImage(side: Int = 96): ByteArray {
    val rows = ByteArray(side * (side * 3 + 1))
    Random.nextBytes(rows)
    for (y in 0 until side) rows[y * (side * 3 + 1)] = 0 // each row starts with "no filter"
    return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
        pngChunk("IHDR", int(side) + int(side) + byteArrayOf(8, 2, 0, 0, 0)) + pngChunk("IDAT", zlib(rows)) + pngChunk("IEND", byteArrayOf())
}

private fun int(v: Int) = ByteArray(4) { (v ushr (24 - it * 8)).toByte() }

internal fun pngChunk(type: String, data: ByteArray): ByteArray {
    val body = type.encodeToByteArray() + data
    return int(data.size) + body + int(crc32(body))
}

/** Random pixels don't compress, so they're stored as they are. */
private fun zlib(data: ByteArray): ByteArray {
    require(data.size <= 0xFFFF)
    val n = data.size
    val header = byteArrayOf(0x78, 0x01, 1, n.toByte(), (n ushr 8).toByte(), n.inv().toByte(), (n.inv() ushr 8).toByte())
    var a = 1
    var b = 0
    for (byte in data) { a = (a + (byte.toInt() and 0xFF)) % 65521; b = (b + a) % 65521 }
    return header + data + int((b shl 16) or a)
}

private fun crc32(data: ByteArray): Int {
    var crc = -1
    for (byte in data) {
        crc = crc xor (byte.toInt() and 0xFF)
        repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xEDB88320.toInt() else crc ushr 1 }
    }
    return crc.inv()
}
