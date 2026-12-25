package com.seanti.gphotosfreer

/** Just enough protobuf for Google Photos' upload requests: varint and length-delimited fields. */
class ProtoWriter {
    private val out = ArrayList<Byte>()

    private fun varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.add(((v and 0x7F) or 0x80).toByte())
            v = v ushr 7
        }
        out.add(v.toByte())
    }

    fun int(field: Int, value: Long) = apply { varint(field.toLong() shl 3); varint(value) }

    fun bytes(field: Int, value: ByteArray) = apply {
        varint((field.toLong() shl 3) or 2)
        varint(value.size.toLong())
        value.forEach(out::add)
    }

    fun string(field: Int, value: String) = bytes(field, value.encodeToByteArray())

    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, ProtoWriter().apply(build).toByteArray())

    fun toByteArray() = out.toByteArray()
}

/** Follows a path of nested message fields and returns the last one's bytes, or null if it isn't there. */
fun ByteArray.protoField(vararg path: Int): ByteArray? {
    var message = this
    for (field in path) message = message.firstField(field) ?: return null
    return message
}

private fun ByteArray.firstField(wanted: Int): ByteArray? {
    var pos = 0
    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(pos < size && shift < 64) { "Unexpected answer from Google" }
            val b = this[pos++].toLong()
            result = result or ((b and 0x7F) shl shift)
            if (b and 0x80 == 0L) return result
            shift += 7
        }
    }
    while (pos < size) {
        val tag = varint()
        val length = when ((tag and 7).toInt()) {
            0 -> { varint(); continue }
            1 -> 8L
            2 -> varint()
            5 -> 4L
            else -> error("Unexpected answer from Google")
        }
        require(length in 0..(size - pos).toLong()) { "Unexpected answer from Google" }
        val value = copyOfRange(pos, pos + length.toInt())
        pos += length.toInt()
        if ((tag ushr 3).toInt() == wanted && (tag and 7) == 2L) return value
    }
    return null
}
