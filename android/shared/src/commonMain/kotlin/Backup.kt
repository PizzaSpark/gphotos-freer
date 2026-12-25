package com.seanti.gphotosfreer

/** A folder on the phone that has photos or videos in it. */
data class BackupFolder(val id: String, val name: String, val count: Int)

/** Automatic backup of [folders] (id to name) to one account. */
data class BackupSettings(val email: String, val folders: Map<String, String>, val lastRun: String? = null)

/** The photos and videos already on the phone. */
interface PhoneLibrary {
    /** At most one per account. */
    var backups: List<BackupSettings>
    suspend fun folders(): List<BackupFolder>

    /** Files in the chosen folders that weren't backed up to this account yet, oldest first. */
    suspend fun newFiles(settings: BackupSettings): List<PickedFile>
    fun markDone(email: String, id: String)
    fun timeNow(): String
}
