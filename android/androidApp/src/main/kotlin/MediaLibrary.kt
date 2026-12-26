package com.seanti.gphotosfreer

import android.Manifest.permission.ACCESS_MEDIA_LOCATION
import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId

private operator fun <T> List<T>.component6() = this[5]

/** Photos and videos on the phone: ones the user picked, and folders for automatic backup. */
class MediaLibrary(private val context: Context) : PhoneLibrary {
    private val prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val table = MediaStore.Files.getContentUri("external")

    fun canRead() = permissions().filter { it != ACCESS_MEDIA_LOCATION }.all(::has)
    private fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override var backups: List<BackupSettings>
        get() {
            val saved = prefs.getString("settings", null) ?: return emptyList()
            val list = JSONArray(if (saved.startsWith("{")) "[$saved]" else saved) // older versions saved only one
            return List(list.length()) { list.getJSONObject(it) }.map {
                val folders = it.getJSONObject("folders")
                BackupSettings(it.getString("email"), folders.keys().asSequence().associateWith(folders::getString), it.optString("lastRun").ifEmpty { null })
            }
        }
        set(value) {
            prefs.edit().putString("settings", JSONArray(value.map {
                JSONObject().put("email", it.email).put("folders", JSONObject(it.folders)).put("lastRun", it.lastRun.orEmpty())
            }).toString()).apply()
            BackupJob.schedule(context, value.isNotEmpty())
        }

    override fun timeNow(): String = DateUtils.formatDateTime(context, System.currentTimeMillis(),
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)

    override suspend fun folders(): List<BackupFolder> = withContext(Dispatchers.IO) {
        val found = mutableMapOf<String, BackupFolder>()
        val columns = arrayOf(MediaColumns.BUCKET_ID, MediaColumns.BUCKET_DISPLAY_NAME, MediaColumns.DATA, MediaColumns.SIZE)
        context.contentResolver.query(table, columns, MEDIA, null, null)?.use {
            while (it.moveToNext()) {
                val id = it.getString(0) ?: continue
                val folder = found[id] ?: BackupFolder(id, it.getString(1) ?: "Phone storage", 0, placeOf(it.getString(2).orEmpty()))
                found[id] = folder.copy(count = folder.count + 1, bytes = folder.bytes + it.getLong(3))
            }
        }
        found.values.toList().tellApart()
            .sortedWith(compareByDescending<BackupFolder> { it.name == "Camera" }.thenByDescending { it.count })
    }

    @Suppress("DEPRECATION") // the old way is only for Android 9 and older
    override suspend fun cover(folder: String): ImageBitmap? = withContext(Dispatchers.IO) {
        val columns = arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE, MediaColumns._ID)
        val uri = context.contentResolver.query(table, columns, "$MEDIA AND ${MediaColumns.BUCKET_ID} = ?", arrayOf(folder), "${MediaColumns.DATE_ADDED} DESC")
            ?.use { if (it.moveToFirst()) address(it.getInt(0), it.getLong(1)) else null } ?: return@withContext null
        try {
            val resolver = context.contentResolver
            when {
                Build.VERSION.SDK_INT >= 29 -> resolver.loadThumbnail(uri, Size(512, 512), null)
                "video" in uri.pathSegments -> MediaStore.Video.Thumbnails.getThumbnail(resolver, ContentUris.parseId(uri), MediaStore.Video.Thumbnails.MINI_KIND, null)
                else -> MediaStore.Images.Thumbnails.getThumbnail(resolver, ContentUris.parseId(uri), MediaStore.Images.Thumbnails.MINI_KIND, null)
            }?.asImageBitmap()
        } catch (_: IOException) { // a damaged file has no picture
            null
        }
    }

    private fun address(type: Int, id: Long) = ContentUris.withAppendedId(
        if (type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    override suspend fun newFiles(settings: BackupSettings, all: Boolean): List<PickedFile> = withContext(Dispatchers.IO) {
        if (!canRead()) throw UploadException("The app can't see your photos. Allow it in the phone's Settings, under Apps, Photos Freer, Permissions.")
        val done = doneFile(settings.email).takeIf { it.exists() }?.readLines()?.toSet().orEmpty()
        val marks = settings.folders.keys.joinToString { "?" }
        rows("$MEDIA AND ${MediaColumns.BUCKET_ID} IN ($marks)", settings.folders.keys.toTypedArray()).filter { all || it.id !in done }
    }

    override fun markDone(email: String, id: String) = doneFile(email).appendText("$id\n")

    private fun doneFile(email: String) = File(context.filesDir, "backed-up-" + Uri.encode(email))

    /** A picked file. The picker hides real names, dates and places, so use the library's own entry when allowed. */
    fun picked(uri: Uri): PickedFile {
        val id = uri.lastPathSegment?.toLongOrNull()
        if (id != null && canRead() && "com.android.providers.media.photopicker" in uri.path.orEmpty()) {
            rows("$MEDIA AND ${MediaColumns._ID} = ?", arrayOf("$id")).singleOrNull()?.let { return it }
        }
        var name = "photo.jpg"
        var size = 0L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) { name = it.getString(0) ?: name; size = it.getLong(1) }
        }
        return PickedFile(name, size) { onRead -> read(uri, name, nameDate(name) ?: (System.currentTimeMillis() / 1000), onRead) }
    }

    private fun nameDate(name: String) = dateFromName(name) { (y, mo, d, h, mi, s) ->
        runCatching { LocalDateTime.of(y, mo, d, h, mi, s).atZone(ZoneId.systemDefault()).toEpochSecond() }.getOrNull()
    }

    private fun rows(where: String, values: Array<String>): List<PickedFile> {
        val found = mutableListOf<PickedFile>()
        val columns = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.SIZE, MediaColumns.DATE_MODIFIED,
            MediaColumns.DATE_TAKEN, MediaStore.Files.FileColumns.MEDIA_TYPE)
        context.contentResolver.query(table, columns, where, values, MediaColumns.DATE_ADDED)?.use {
            while (it.moveToNext()) {
                val (id, size, modified) = listOf(it.getLong(0), it.getLong(2), it.getLong(3))
                val name = it.getString(1) ?: continue
                if (size <= 0) continue
                val taken = if (!it.isNull(4)) it.getLong(4) / 1000 else nameDate(name) ?: modified
                val uri = address(it.getInt(5), id).let { uri ->
                    // Without this, Android strips the place a photo was taken.
                    if (Build.VERSION.SDK_INT >= 29 && has(ACCESS_MEDIA_LOCATION)) MediaStore.setRequireOriginal(uri) else uri
                }
                found += PickedFile(name, size, "$id:$size:$modified") { onRead -> read(uri, name, taken, onRead) }
            }
        }
        return found
    }

    /** Reads the file once: its exact size and hash must match what gets uploaded. */
    private suspend fun read(uri: Uri, name: String, time: Long, onRead: (Long) -> Unit): LocalMedia = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-1")
        var size = 0L
        DigestInputStream(stream(uri), digest).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                onRead(size)
                ensureActive()
            }
        }
        PhoneFile(uri, name, size, time, digest.digest())
    }

    private fun stream(uri: Uri) = context.contentResolver.openInputStream(uri) ?: throw UploadException("Couldn't open that file.")

    private inner class PhoneFile(
        private val uri: Uri, override val name: String, override val size: Long, override val modifiedSeconds: Long, private val hash: ByteArray,
    ) : LocalMedia {
        override suspend fun sha1() = hash
        override fun open() = stream(uri).toByteReadChannel(Dispatchers.IO)
    }

    companion object {
        private const val MEDIA = "media_type IN (1, 3)" // images and videos

        fun permissions(): List<String> = listOfNotNull(
            READ_MEDIA_IMAGES.takeIf { Build.VERSION.SDK_INT >= 33 }, READ_MEDIA_VIDEO.takeIf { Build.VERSION.SDK_INT >= 33 },
            READ_EXTERNAL_STORAGE.takeIf { Build.VERSION.SDK_INT < 33 }, ACCESS_MEDIA_LOCATION.takeIf { Build.VERSION.SDK_INT >= 29 },
        )
    }
}
