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

    /** Files in the chosen folders that weren't backed up to this account yet, oldest first. */
    suspend fun newFiles(settings: BackupSettings): List<PickedFile>
    fun markDone(email: String, id: String)
    fun timeNow(): String
}
