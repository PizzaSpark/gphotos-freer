package com.seanti.gphotosfreer

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

/** Draws every state in light and dark. Saves the pictures when -Pshots=<folder> is given. */
class ScreensTest {
    @Test
    fun drawsEveryState() {
        val gb = 1L shl 30
        val item = CloudItem("a", "b", "IMG_1234.jpg", 4_000_000, 4_000_000, 0, true)
        val home = HomeState(listOf("someone@gmail.com"), "someone@gmail.com", storage = Storage(14 * gb, 15 * gb, gb / 3, gb / 4, 13 * gb))
        val moving = Tracker(listOf("DJI_0008.MP4" to 1_203_644_469L, "IMG_2041.jpg" to 4_100_000L, "IMG_2042.jpg" to 3_900_000L)).run {
            rows[1].step = Step.Done; rows[0].step = Step.Uploading; rows[0].bytes = 310_000_000
            snapshot(0); rows[0].bytes = 341_000_000; snapshot(6000)
        }
        val states = mapOf(
            "signed-out" to HomeState(),
            "problem" to HomeState(status = Status.Problem("Google didn't accept the sign-in (BadAuthentication).")),
            "home" to home,
            "update" to home.copy(update = Update("1.2.0", "")),
            "folders" to home.copy(folders = listOf(BackupFolder("1", "Camera", 481), BackupFolder("2", "Facebook", 20, "DCIM"), BackupFolder("3", "Facebook", 7, "Pictures"))),
            "working" to home.copy(status = Status.Working("Uploading 3 of 8", moving)),
            "found" to home.copy(found = List(40) { item.copy(mediaKey = "$it") }, moved = listOf(Moved(item, "n")), check = FreeCheck.Free, batteryLimited = true,
                status = Status.Done("1 item copied for free. Next, review the old copies below and move them to Trash.", "Copies ready")),
        )
        for (dark in listOf(false, true)) for ((name, state) in states) {
            val scene = ImageComposeScene(824, 1784, Density(2f)) { AppTheme(dark = dark) { App(state, Actions(), detailsOpen = dark) } }
            try {
                scene.render(0)
                val image = scene.render(1_000_000_000)
                System.getProperty("shots")?.let {
                    File(it, "$name-${if (dark) "dark" else "light"}.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                }
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun testPictureIsARealPng() = assertEquals(96, ImageIO.read(ByteArrayInputStream(testImage())).width)

    @Test
    fun pullingDownRefreshes() {
        var refreshed = 0
        val state = HomeState(listOf("a@gmail.com"), "a@gmail.com")
        fun pull(state: HomeState, distance: Int) {
            val scene = ImageComposeScene(824, 1784, Density(2f)) { AppTheme { App(state, Actions(refresh = { refreshed++ })) } }
            try {
                var time = 0L
                fun touch(type: PointerEventType, y: Float) {
                    scene.sendPointerEvent(type, Offset(400f, y), timeMillis = time, type = PointerType.Touch)
                    time += 16
                    scene.render(time * 1_000_000)
                }
                scene.render(0)
                touch(PointerEventType.Press, 200f)
                for (step in 1..20) touch(PointerEventType.Move, 200f + distance * step / 20f)
                touch(PointerEventType.Release, 200f + distance)
                repeat(20) { time += 16; scene.render(time * 1_000_000) }
            } finally {
                scene.close()
            }
        }
        pull(state, 60)
        assertEquals(0, refreshed, "a small pull does nothing")
        pull(state, 900)
        assertEquals(1, refreshed)
        pull(state.copy(status = Status.Working("Uploading...")), 900)
        assertEquals(1, refreshed, "not while something is running")
    }
}
