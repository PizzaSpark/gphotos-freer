package com.seanti.gphotosfreer

import androidx.compose.ui.graphics.ImageBitmap

/**
 * A folder on the phone that has photos or videos in it. [place] is where it is, when another folder has the same name.
 */
data class BackupFolder(val id: String, val name: String, val count: Int, val place: String? = null, val bytes: Long = 0) {
    val label get() = if (place == null) name else "$name ($place)"
}

/** Where the folder of a file is: "DCIM" for /storage/emulated/0/DCIM/Facebook/photo.jpg. */
fun placeOf(path: String): String {
    val parts = path.split('/').filter { it.isNotEmpty() }
    val onCard = parts.getOrNull(1) != "emulated"
    val above = parts.drop(if (onCard) 2 else 3).dropLast(2)
    return (listOfNotNull("SD card".takeIf { onCard }) + above).joinToString("/").ifEmpty { "Phone storage" }
}

private val DATE_IN_NAME = Regex("""(?<!\d)((?:19|20)\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])(?:[-_ T.]?([01]\d|2[0-3])[-_.:]?([0-5]\d)[-_.:]?([0-5]\d))?(?!\d)""")
private val MILLIS_IN_NAME = Regex("""(?:FB_IMG|received|IMG)_(1[3-9]\d{11})(?!\d)""")

/** When a file was made, from a name like IMG_20250107_154557.jpg or FB_IMG_1735052659874.jpg. [local] turns year..second into epoch seconds, or null for a day that doesn't exist. */
fun dateFromName(name: String, local: (List<Int>) -> Long?): Long? {
    MILLIS_IN_NAME.find(name)?.let { return it.groupValues[1].toLong() / 1000 }
    val parts = DATE_IN_NAME.find(name)?.groupValues?.drop(1) ?: return null
    return local(parts.map { it.toIntOrNull() ?: 0 })
}

/** Keeps the place only for folders that share a name. */
fun List<BackupFolder>.tellApart(): List<BackupFolder> {
    val shared = groupingBy { it.name.lowercase() }.eachCount()
    return map { if (shared[it.name.lowercase()] == 1) it.copy(place = null) else it }
}

/** Automatic backup of [folders] (id to name) to one account. */
data class BackupSettings(val email: String, val folders: Map<String, String>, val lastRun: String? = null)

/** The photos and videos already on the phone. */
interface PhoneLibrary {
    /** At most one per account. */
    var backups: List<BackupSettings>
    suspend fun folders(): List<BackupFolder>

    /** The newest picture in a folder. */
    suspend fun cover(folder: String): ImageBitmap?

    /** Files in the chosen folders that weren't backed up to this account yet, or [all] of them, oldest first. */
    suspend fun newFiles(settings: BackupSettings, all: Boolean = false): List<PickedFile>
    fun markDone(email: String, id: String)
    fun timeNow(): String
}
