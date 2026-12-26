package com.seanti.gphotosfreer

import android.app.ActivityManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.webkit.CookieManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.io.SequenceInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.ZipInputStream

/** Keeps the originals being copied in the app's own temporary folder, each in a folder of its own. */
class PhoneWorkspace(private val context: Context) : Workspace {
    private val folder = File(context.cacheDir, "move")

    override fun freeBytes() = folder.apply { mkdirs() }.usableSpace

    override fun onWifi() = context.getSystemService(ConnectivityManager::class.java)
        .run { getNetworkCapabilities(activeNetwork) }?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true

    override fun advice(): Advice {
        val network = context.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork) }
        return advise(context.getSystemService(ActivityManager::class.java).isLowRamDevice, onWifi(), network?.linkUpstreamBandwidthKbps)
    }

    override suspend fun fetch(url: String, item: CloudItem, onBytes: (Long) -> Unit): LocalMedia = withContext(Dispatchers.IO) {
        val folder = own(item).apply { mkdirs() }
        val download = File(folder, "download")
        val scope = this
        connect(url).run {
            try {
                inputStream.use { from ->
                    download.outputStream().use { to ->
                        val buffer = ByteArray(1 shl 16)
                        var total = 0L
                        while (true) {
                            val n = from.read(buffer)
                            if (n < 0) break
                            to.write(buffer, 0, n)
                            total += n
                            onBytes(total)
                            scope.ensureActive()
                        }
                    }
                }
            } finally {
                disconnect()
            }
        }
        val zipped = download.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
        val original = if (zipped) File(folder, "original").also { unzip(download, it) } else download
        if (original.length() != item.size) throw UploadException("The download is incomplete.") // never replace an original with something else
        if (item.live && !original.inputStream().use { file ->
            val buffer = ByteArray(1 shl 16)
            hasVideoInside { buffer.copyOf(maxOf(0, file.read(buffer))) }
        }) throw UploadException("It's a Live Photo with its video in a second file.") // copying only the photo would lose the video
        val marker = RandomAccessFile(original, "r").use { file ->
            markerFor(item.size) { offset, count ->
                file.seek(minOf(offset, item.size))
                ByteArray(minOf(count.toLong(), maxOf(0, item.size - offset)).toInt()).also(file::readFully)
            }
        } ?: throw UploadException("This kind of file can't be moved yet.")
        MarkedFile(original, marker, item)
    }

    override suspend fun picture(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        connect(url).run {
            try { BitmapFactory.decodeStream(inputStream)?.asImageBitmap() } finally { disconnect() }
        }
    }

    private fun own(item: CloudItem) = File(folder, item.mediaKey)

    override fun clear(item: CloudItem) { own(item).deleteRecursively() }

    override fun clearAll() { folder.deleteRecursively() }

    private fun unzip(zip: File, to: File) = ZipInputStream(zip.inputStream().buffered(1 shl 16)).use { entries ->
        entries.nextEntry ?: throw UploadException("The download is empty.")
        to.outputStream().use { entries.copyTo(it, 1 shl 20) }
        if (entries.nextEntry != null) throw UploadException("This item has more than one file.") // a Live Photo
    }

    /** Follows Google's redirects with the hidden page's sign-in, which Google only sends to its own sites. */
    private fun connect(link: String): HttpURLConnection {
        var url = URL(link)
        repeat(10) {
            check(url.protocol == "https" && GOOGLE.any { url.host == it || url.host.endsWith(".$it") }) { "Unexpected download address" }
            val answer = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 30_000
                readTimeout = 120_000
                setRequestProperty("User-Agent", HiddenPage.DESKTOP)
                CookieManager.getInstance().getCookie(url.toString())?.let { setRequestProperty("Cookie", it) }
            }
            val code = answer.responseCode
            answer.headerFields["Set-Cookie"]?.forEach { CookieManager.getInstance().setCookie(url.toString(), it) }
            if (code in 300..399) {
                url = URL(url, answer.getHeaderField("Location") ?: throw UploadException("Google didn't send the file."))
                answer.disconnect()
            } else {
                if (code != 200 || answer.contentType.orEmpty().startsWith("text/")) throw UploadException("Google didn't send the file.")
                return answer
            }
        }
        throw UploadException("Google didn't send the file.")
    }

    private companion object { val GOOGLE = listOf("google.com", "googleusercontent.com") }
}

/** The original with the marker slipped in while it's read, so the file isn't written twice. */
private class MarkedFile(private val file: File, private val marker: Marker, item: CloudItem) : LocalMedia {
    override val name = item.name
    override val size = file.length() + marker.bytes.size
    override val modifiedSeconds = item.takenMillis / 1000

    override suspend fun sha1(): ByteArray = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-1")
        stream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        digest.digest()
    }

    override fun open() = stream().toByteReadChannel(Dispatchers.IO)

    private fun stream(): InputStream = SequenceInputStream(Collections.enumeration(listOf(
        ByteArrayInputStream(marker.head),
        Start(file.inputStream().apply { channel.position(marker.head.size.toLong()) }.buffered(1 shl 16), marker.position - marker.head.size),
        ByteArrayInputStream(marker.bytes),
        file.inputStream().apply { channel.position(marker.position) }.buffered(1 shl 16),
    )))

    /** Only the first [left] bytes. */
    private class Start(private val from: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else from.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (left <= 0) -1 else from.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        override fun close() = from.close()
    }
}
