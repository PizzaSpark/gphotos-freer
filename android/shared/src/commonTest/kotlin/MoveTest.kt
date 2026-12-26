package com.seanti.gphotosfreer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MoveTest {
    private fun hex(text: String) = text.replace(" ", "").hexToByteArray()
    private fun marker(file: ByteArray) = markerFor(file.size.toLong()) { at, n ->
        file.copyOfRange(minOf(at.toInt(), file.size), minOf(at.toInt() + n, file.size))
    }
    private fun box(type: String, body: Int) = hex((body + 8).toString(16).padStart(8, '0')) + type.encodeToByteArray() + ByteArray(body)

    @Test
    fun jpegNoteGoesRightAfterCameraDetails() {
        val exif = hex("FFE1 000A") + "Exif".encodeToByteArray() + ByteArray(4)
        val file = hex("FFD8") + exif + hex("FFE2 0006 4D504600 FFDB 0004 0000 FFD9 00000000")
        val m = assertNotNull(marker(file))
        assertEquals(2L + exif.size, m.position)
        assertEquals("fffe000e", m.bytes.copyOf(4).toHexString())
        assertEquals(16, m.bytes.size)
    }

    @Test
    fun videoGetsAnIgnoredBoxAtTheEnd() {
        val file = box("ftyp", 12) + box("mdat", 40) + box("moov", 20)
        val m = assertNotNull(marker(file))
        assertEquals(file.size.toLong(), m.position)
        assertEquals(m.bytes.size, m.bytes[3].toInt())
    }

    @Test
    fun filesThatCouldBreakAreLeftAlone() {
        assertNull(marker(box("ftyp", 12) + hex("00000000") + "mdat".encodeToByteArray() + ByteArray(9))) // runs to the end
        assertNull(marker(box("ftyp", 12) + ByteArray(5)))                 // something after the last box
        assertNull(marker("RIFF....WEBPVP8 ".encodeToByteArray()))
    }

    @Test
    fun motionPhotoKeepsItsVideoWhereItCountsFrom() {
        val start = box("ftyp", 12) + box("meta", 30) + box("mdat", 50)
        val m = assertNotNull(marker(start + box("mpvd", 40)))
        assertEquals(start.size.toLong(), m.position)
        assertEquals(m.bytes.size, m.bytes[3].toInt())
    }

    @Test
    fun tellsMotionPhotosFromLivePhotos() {
        fun inside(file: ByteArray, step: Int) = file.toList().chunked(step).map { it.toByteArray() }.iterator().let { parts -> hasVideoInside { if (parts.hasNext()) parts.next() else ByteArray(0) } }
        val heic = hex("00000018") + "ftypheic".encodeToByteArray() + ByteArray(40)
        val video = hex("00000018") + "ftypmp42".encodeToByteArray() + ByteArray(20)
        val jpeg = hex("FFD8FFE1") + ByteArray(50) + hex("FFD9")
        for (step in listOf(1, 5, 11, 1000)) {
            assertEquals(listOf(false, true, false, true), listOf(heic, heic + hex("00000024") + "mpvd".encodeToByteArray() + video, jpeg, jpeg + video).map { inside(it, step) }, "step $step")
        }
    }

    @Test
    fun webpLengthIncludesTheNote() {
        val file = "RIFF".encodeToByteArray() + hex("1A000000") + "WEBPVP8 ".encodeToByteArray() + hex("0E000000") + ByteArray(14)
        val m = assertNotNull(marker(file))
        assertEquals(file.size.toLong(), m.position)
        val result = m.head + file.drop(m.head.size) + m.bytes
        assertEquals(result.size - 8, result[4].toInt())
        assertEquals("RIFF", result.copyOf(4).decodeToString())
        assertNull(marker(file + 0)) // something after its end
    }

    @Test
    fun tiffAndRawGetTheNoteAtTheEnd() {
        for (start in listOf("49492A00 08000000", "4D4D002A 00000008")) {
            val file = hex(start) + ByteArray(30)
            assertEquals(file.size.toLong(), assertNotNull(marker(file)).position)
        }
    }

    @Test
    fun readsStorage() {
        fun row(key: String, n: Long) = """["$key","",[null,null,"x"],[null,null,"storage/management/$key"],["label",$n],3]"""
        val s = assertNotNull(parseStorage("[[${row("drive", 8940174648)},${row("gmail", 606747339)}]]", "Storage used\n8.89 GB of 400 GB\n"))
        assertEquals(listOf(8940174648, 606747339, 0), listOf(s.drive, s.gmail, s.photos))
        assertEquals("8.89 GB" to "400.00 GB", sizeText(s.used + 5_000_000) to sizeText(s.total))
        assertNull(parseStorage(null, "Something went wrong"))
    }

    @Test
    fun sameGmailAccount() = assertEquals(accountKey("Some.One@gmail.com"), accountKey("someone@googlemail.com"))

    @Test
    fun progressCountsBothPasses() {
        val t = Tracker(listOf("a" to 100L, "b" to 300L), passes = 2)
        t.snapshot(0)
        t.rows[0].step = Step.Done; t.rows[0].earlier = 100; t.rows[0].bytes = 100
        t.rows[1].step = Step.Downloading; t.rows[1].bytes = 200
        val now = t.snapshot(4000)
        assertEquals(listOf(400L, 800L, 100L, 4L), listOf(now.handled, now.total, now.speed, now.secondsLeft))
        assertEquals(1, now.finished)
        assertEquals("about 1 minute" to "about 5 minutes", timeText(60) to timeText(290))
    }

    @Test
    fun gifGetsACommentBeforeItsEnd() {
        val gif = "GIF89a".encodeToByteArray() + ByteArray(20) + 0x3B
        val m = assertNotNull(marker(gif))
        assertEquals(gif.size - 1L, m.position)
        assertEquals(listOf(0x21, 0xFE, 12), m.bytes.take(3).map { it.toInt() and 0xFF })
        assertEquals(12 + 4, m.bytes.size)
        assertEquals(0, m.bytes.last())
        assertNull(marker(gif + 0)) // something after the end mark
    }
}
