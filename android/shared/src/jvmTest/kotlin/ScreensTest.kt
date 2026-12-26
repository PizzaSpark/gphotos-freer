package com.seanti.gphotosfreer

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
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
        val on = home.copy(backups = listOf(BackupSettings("someone@gmail.com", mapOf("1" to "Camera", "2" to "Facebook (DCIM)", "3" to "Instagram"), "Dec 25, 9:48 PM")))
        val found = home.copy(found = List(40) { item.copy(mediaKey = "$it", name = "IMG_${1200 + it}.jpg") })
        val copied = found.copy(moved = List(12) { Moved(found.found!![it], "n$it", shared = it < 2) })
        val folders = listOf(BackupFolder("1", "Camera", 481, bytes = 9 * gb), BackupFolder("4", "Screenshots", 338, bytes = gb / 2), BackupFolder("2", "Facebook", 20, "DCIM", gb / 50),
            BackupFolder("3", "Facebook", 7, "Pictures", gb / 90), BackupFolder("5", "Instagram", 75, bytes = gb / 4), BackupFolder("6", "Download", 38, bytes = gb / 9))
        val states = mapOf(
            "signed-out" to (HomeState() to Screen.Home),
            "problem" to (HomeState(status = Status.Problem("Google didn't accept the sign-in (BadAuthentication).")) to Screen.Home),
            "add-account" to (home to Screen.AddAccount),
            "home" to (home to Screen.Home),
            "home-on" to (on to Screen.Home),
            "notices" to (on.copy(update = Update("1.3.0", ""), batteryLimited = true) to Screen.Home),
            "checking" to (on.copy(status = Status.Working("Checking that uploads are free...")) to Screen.Home),
            "done" to (on.copy(status = Status.Done("8 items backed up in original quality, using none of your storage.", "You saved 1.2 GB")) to Screen.Home),
            "working" to (home.copy(status = Status.Working("Uploading 3 of 8", moving)) to Screen.Home),
            "folders" to (on.copy(folders = folders) to Screen.Home),
            "space" to (home to Screen.Space),
            "space-found" to (found to Screen.Space),
            "space-skipped" to (found.copy(skipped = mapOf("0" to "its date was changed in Google Photos", "1" to "this kind of file can't be moved yet"), options = Options(4, What.Photos, 5)) to Screen.Space),
            "space-copied" to (copied.copy(status = Status.Done("12 items copied for free. Next, review the old copies.", "Copies ready")) to Screen.Space),
            "space-none" to (home.copy(storage = Storage(gb, 15 * gb, gb, 0, 0)) to Screen.Space),
            "folders-once" to (on.copy(folders = folders, once = true) to Screen.Home),
            "settings" to (on to Screen.Settings),
            "review" to (copied to Screen.Review),
        )
        val picture = ImageIO.read(ByteArrayInputStream(testImage())).toComposeImageBitmap()
        for (dark in listOf(false, true)) for ((name, shown) in states) {
            val scene = ImageComposeScene(824, 1784, Density(2f)) { AppTheme(dark = dark) { App(shown.first, Actions(cover = { picture }, preview = { _, _ -> picture }), shown.second, detailsOpen = dark) } }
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
