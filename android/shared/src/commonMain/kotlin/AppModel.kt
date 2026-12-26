package com.seanti.gphotosfreer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** What the app is doing, or how the last thing went. */
sealed interface Status {
    data object Idle : Status
    data class Working(val text: String, val transfer: Transfer? = null) : Status
    data class Done(val text: String, val title: String = "Done") : Status
    data class Problem(val text: String) : Status
}

enum class FreeCheck { Unknown, Checking, Free, NotFree }

/** Saved sign-ins, kept encrypted on the phone. */
interface AccountStore {
    fun emails(): List<String>
    fun load(email: String): String?
    fun save(email: String, signIn: String)
    fun remove(email: String)
    fun picture(email: String): ImageBitmap?
    fun savePicture(email: String, image: ByteArray)
    var last: String?

    /** The last known storage, shown while the app asks Google again. */
    fun storage(email: String): Storage?
    fun saveStorage(email: String, storage: Storage)
}

/** A file the user picked. [read] gives its exact size and hash, reporting the bytes read so far. */
class PickedFile(val name: String, val size: Long, val id: String? = null, val read: suspend (onRead: (Long) -> Unit) -> LocalMedia)

/** Room on the phone for one original at a time. */
interface Workspace {
    fun freeBytes(): Long

    /** Downloads an original and adds the [Marker]. Fails unless its size is exactly right. */
    suspend fun fetch(url: String, item: CloudItem, onBytes: (Long) -> Unit): LocalMedia

    suspend fun picture(url: String): ImageBitmap?
    fun clear()
}

/** An old copy that takes up space, and its new free copy. [shared]: the old one is in a shared album, which the new one won't join. */
data class Moved(val old: CloudItem, val newKey: String, val shared: Boolean = false)

/** What the screens show. */
data class HomeState(
    val emails: List<String> = emptyList(),
    val email: String? = null,
    val pictures: Map<String, ImageBitmap> = emptyMap(),
    val storage: Storage? = null,
    val refreshing: Boolean = false,
    val found: List<CloudItem>? = null,
    val moved: List<Moved> = emptyList(),
    val check: FreeCheck = FreeCheck.Unknown,
    val status: Status = Status.Idle,
    val backups: List<BackupSettings> = emptyList(), // of all accounts
    val batteryLimited: Boolean = false, // the phone may stop the app in the background
    val update: Update? = null,
    val folders: List<BackupFolder>? = null, // while choosing what to back up
) {
    val busy get() = status is Status.Working
    val backup get() = backups.find { it.email == email }
}

class AppModel(
    private val scope: CoroutineScope,
    private val http: HttpClient,
    private val store: AccountStore,
    private val workspace: Workspace,
    private val library: PhoneLibrary,
    private val site: (GoogleAccount) -> PhotosSite,
    private val sha1: (ByteArray) -> ByteArray,
    private val version: String,
) {
    var state by mutableStateOf(HomeState())
        private set
    private var account: GoogleAccount? = null
    private var web: PhotosSite? = null
    private val skipped = mutableSetOf<String>() // couldn't be moved; don't try them again in the next round
    private val previews = mutableMapOf<String, ImageBitmap>()

    init { select(store.last ?: store.emails().firstOrNull()) }

    /** The screen opened. */
    fun opened() { if (!state.busy) refresh(asked = false) }

    fun switchTo(email: String?) {
        if (state.busy) return
        select(email)
        refresh(asked = false)
    }

    private fun select(email: String?) {
        account = email?.let(store::load)?.let { runCatching { GoogleAccount(http, it) }.getOrNull() }
        web = account?.let(site)
        account?.let { store.last = it.email }
        skipped.clear()
        previews.clear()
        state = HomeState(store.emails(), account?.email, pictures(), account?.let { store.storage(it.email) }, state.refreshing, status = state.status, backups = library.backups, batteryLimited = state.batteryLimited, update = state.update)
    }

    private fun pictures() = store.emails().mapNotNull { email -> store.picture(email)?.let { email to it } }.toMap()

    /** Only decoration: without it, the account shows its first letter. */
    private suspend fun readPicture() {
        val email = state.email ?: return
        try {
            val url = web!!.pictureUrl() ?: return
            store.savePicture(email, http.get(url).also { if (!it.status.isSuccess()) return }.bodyAsBytes())
            state = state.copy(pictures = pictures())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    fun finishSignIn(email: String, code: String) = work("Finishing the sign-in...") {
        val signedIn = GoogleAccount.signIn(http, email, code)
        store.save(signedIn.email, signedIn.saved)
        stopRefreshing()
        select(signedIn.email)
        readStorage()
        readPicture()
        null
    }

    fun signOut() {
        if (state.busy) return
        library.backups = library.backups.filter { it.email != state.email }
        state.email?.let(store::remove)
        store.last = null
        switchTo(store.emails().firstOrNull())
    }

    private var refreshing: Job? = null
    private var refreshingFor: String? = null

    /** Call before changing accounts inside other work. */
    private suspend fun stopRefreshing() { refreshing?.cancelAndJoin() }

    /** Updates the storage numbers without getting in the way of anything else. */
    fun refresh(asked: Boolean = true) {
        val email = state.email
        val before = refreshing?.takeIf { it.isActive }
        if (email == null || (before != null && refreshingFor == email)) return
        state = state.copy(refreshing = true)
        refreshingFor = email
        refreshing = scope.launch {
            before?.cancelAndJoin() // the hidden page can only show one account at a time
            state = state.copy(refreshing = true)
            try {
                readStorage()
                readPicture()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline is fine when nobody asked, but a lost sign-in needs the user.
                if (state.email == email && !state.busy && (asked || e is SignInException)) state = state.copy(status = problem(e))
            } finally {
                state = state.copy(refreshing = false)
            }
        }
    }

    private suspend fun readStorage() {
        val email = account!!.email
        val storage = web!!.storage()
        store.saveStorage(email, storage)
        if (state.email == email) state = state.copy(storage = storage)
    }

    /** A picture of an item in Google Photos, or null if there's none (yet). */
    suspend fun preview(mediaKey: String, large: Boolean): ImageBitmap? {
        if (!large) previews[mediaKey]?.let { return it }
        return try {
            val url = web?.pictureOf(mediaKey) ?: return null
            workspace.picture(url + if (large) "=w1600-h1600" else "=w400-h400-c")?.also { if (!large) previews[mediaKey] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Finds everything that takes up space. */
    fun scan() = work("Looking for what takes up space...") {
        val found = web!!.scan { seen, taking -> doing("Looked at $seen items. $taking take up space.") }
        state = state.copy(found = found.filter { it.owned && !it.live })
        null
    }

    fun checkFree() = work("Checking with a tiny test picture...") { checkFreeNow(); null }

    /** Uploads one tiny picture, asks Google whether it takes up space, then trashes it. */
    private suspend fun checkFreeNow() {
        state = state.copy(check = FreeCheck.Checking)
        var answer = FreeCheck.Unknown
        try {
            val bytes = testImage()
            val picture = object : LocalMedia {
                override val name = "photos-freer-check-${Random.nextInt(100000, 999999)}.png"
                override val size = bytes.size.toLong()
                override val modifiedSeconds = Clock.System.now().epochSeconds
                override suspend fun sha1() = sha1(bytes)
                override fun open() = ByteReadChannel(bytes)
            }
            val key = PhotosUploader(http, account!!).upload(picture).mediaKey
            answer = when (isFree(key, picture.size)) { true -> FreeCheck.Free; false -> FreeCheck.NotFree; null -> FreeCheck.Unknown }
            web!!.details(key)?.let { web!!.trash(listOf(it.dedupKey)) }
        } finally {
            state = state.copy(check = answer)
        }
        if (answer == FreeCheck.Unknown) throw SiteException("Google didn't say whether the test picture takes up space. Try again later.")
    }

    /** Whether a new upload is complete, original quality and free. Google can take a few seconds to decide. */
    private suspend fun isFree(mediaKey: String, size: Long): Boolean? {
        repeat(10) {
            val info = web!!.info(listOf(mediaKey))[mediaKey]
            if (info?.takesUpSpace != null && info.size == size) return !info.takesUpSpace && info.original
            delay(3000)
        }
        return null
    }

    private suspend fun requireFree() {
        if (state.check != FreeCheck.Free) {
            doing("Checking that uploads are free...")
            checkFreeNow()
        }
        if (state.check != FreeCheck.Free) throw UploadException("Uploads aren't free any more, so nothing was uploaded.")
    }

    /** Uploads files, but only while uploads are still free. */
    fun upload(files: List<PickedFile>) = work("Checking that uploads are free...") { uploadAll(files) }

    /** Lists the phone's folders, so the user can choose what to back up. */
    fun chooseFolders() = work("Looking at your folders...") { state = state.copy(folders = library.folders()); null }

    fun closeFolders() { state = state.copy(folders = null) }

    /** Turns automatic backup on for the current account, or off with no folders. Other accounts keep theirs. */
    fun saveBackup(folders: List<BackupFolder>) {
        val email = state.email ?: return
        val before = library.backups.find { it.email == email }
        library.backups = library.backups.filter { it.email != email } +
            listOfNotNull(BackupSettings(email, folders.associate { it.id to it.label }, before?.lastRun).takeIf { folders.isNotEmpty() })
        state = state.copy(backups = library.backups, folders = null)
    }

    /** Uploads what's new in this account's folders. An [automatic] run does every account, and stays quiet unless something is wrong. */
    fun backUp(automatic: Boolean = false): Job? {
        val backups = library.backups.filter { automatic || it.email == state.email }.ifEmpty { return null }
        val before = state
        return work("Looking for new photos and videos...") {
            var end: Status.Done? = null
            val problems = mutableListOf<String>()
            try {
                for (backup in backups) {
                    try {
                        end = backUp(backup)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) { // the other accounts can still go on
                        if (backups.size == 1) throw e
                        problems += "${backup.email}: ${problem(e).text}"
                    }
                }
            } finally {
                if (state.email != before.email) {
                    select(before.email)
                    state = state.copy(found = before.found, moved = before.moved) // copies waiting for review
                }
                state = state.copy(backups = library.backups)
            }
            if (problems.isNotEmpty()) throw UploadException(problems.joinToString("\n"))
            end.takeUnless { automatic }
        }
    }

    private suspend fun backUp(backup: BackupSettings): Status.Done {
        if (state.email != backup.email) { stopRefreshing(); select(backup.email) }
        if (state.email != backup.email) throw SignInException("Sign in to ${backup.email} again.")
        val files = library.newFiles(backup)
        val end = if (files.isEmpty()) Status.Done("Everything in your folders is already backed up.", "Up to date") else uploadAll(files)
        library.backups = library.backups.map { if (it.email == backup.email) it.copy(lastRun = library.timeNow()) else it }
        return end
    }

    private suspend fun uploadAll(files: List<PickedFile>): Status.Done {
        requireFree()
        val uploader = PhotosUploader(http, account!!)
        val tracker = Tracker(files.map { it.name to it.size })
        val new = mutableMapOf<String, Pair<Tracker.Row, Long>>() // by media key, with the uploaded size
        val email = account!!.email
        val before = mutableMapOf<String, Tracker.Row>() // by media key: Google already had these
        track(tracker, "Uploading") {
            files.zip(tracker.rows).forEach { (file, row) ->
                orSkip(row) {
                    row.step = Step.Reading
                    val media = file.read {}
                    row.size = media.size
                    row.step = Step.Uploading
                    val result = uploader.upload(media) { row.bytes = it }
                    row.step = if (result.alreadyThere) Step.AlreadyThere else Step.Checking
                    if (result.alreadyThere) before[result.mediaKey] = row else new[result.mediaKey] = row to media.size
                    file.id?.let { library.markDone(email, it) }
                }
            }
            confirmFree(new)
            if (before.isNotEmpty()) { // Google also recognizes files that are in Trash
                val present = web!!.info(before.keys.toList())
                before.forEach { (key, row) -> if (key !in present) row.step = Step.InTrash }
            }
        }
        val saved = new.values.filter { it.first.step == Step.Done }
        val there = tracker.rows.count { it.step == Step.AlreadyThere }
        val trashed = tracker.rows.count { it.step == Step.InTrash }
        val failed = tracker.rows.count { it.step == Step.Failed }
        val unsure = tracker.rows.count { it.step == Step.Checking }
        if (failed == files.size) throw UploadException("Nothing was uploaded. Check your internet and try again.")
        return Status.Done(listOfNotNull(
            "${count(saved.size)} backed up in original quality, using none of your storage.".takeIf { saved.isNotEmpty() },
            "$there already in Google Photos.".takeIf { there > 0 },
            "${count(trashed)} in your Google Photos Trash. Restore ${if (trashed == 1) "it" else "them"} there to keep ${if (trashed == 1) "it" else "them"}.".takeIf { trashed > 0 },
            "${count(unsure)} uploaded, but Google hasn't said yet whether ${if (unsure == 1) "it's" else "they're"} free.".takeIf { unsure > 0 },
            "${count(failed)} didn't upload. Pick them again to retry.".takeIf { failed > 0 },
        ).joinToString(" "), if (saved.isNotEmpty()) "You saved ${sizeText(saved.sumOf { it.second })}" else "Done")
    }

    /** Asks Google about all new uploads together. Stops everything if one takes up space. */
    private suspend fun confirmFree(new: Map<String, Pair<Tracker.Row, Long>>) {
        repeat(10) {
            val waiting = new.filterValues { it.first.step == Step.Checking }
            if (waiting.isEmpty()) return
            web!!.info(waiting.keys.toList()).forEach { (key, info) ->
                val (row, size) = waiting[key] ?: return@forEach
                if (info.takesUpSpace == true) {
                    state = state.copy(check = FreeCheck.NotFree)
                    throw UploadException("Google counted ${row.name} towards your storage. Uploading is paused.")
                }
                if (info.takesUpSpace == false && info.original && info.size == size) row.step = Step.Done
            }
            if (waiting.values.any { it.first.step == Step.Checking }) delay(3000)
        }
    }

    /** Re-uploads one round of old items for free. Nothing is trashed until [trashOld]. */
    fun moveRound() = work("Checking that uploads are free...") {
        requireFree()
        val round = nextRound()
        if (round.isEmpty()) return@work Status.Done("Nothing left that can be moved.")
        val uploader = PhotosUploader(http, account!!)
        val tracker = Tracker(round.map { it.name to it.size }, passes = 2)
        try {
            track(tracker, "Copying") {
                round.zip(tracker.rows).forEach { (item, row) ->
                    orSkip(row) {
                        val moved = move(item, uploader, row)
                        row.step = if (moved == null) Step.Failed else Step.Done
                        if (moved != null) state = state.copy(moved = state.moved + moved)
                    }
                    workspace.clear()
                    if (row.step == Step.Failed) skipped += item.mediaKey
                }
            }
        } finally {
            workspace.clear()
        }
        val done = tracker.rows.count { it.step == Step.Done }
        Status.Done("${count(done)} copied for free." +
            (if (done > 0) " Next, review them." else "") +
            if (done < round.size) " ${count(round.size - done)} skipped and left as they were." else "", if (done > 0) "Copies ready" else "Nothing copied")
    }

    /** One bad file doesn't stop the others, but a sign-in problem does. */
    private suspend fun orSkip(row: Tracker.Row, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignInException) {
            throw e
        } catch (_: Exception) {
            row.step = Step.Failed
        }
    }

    /** Shows [tracker] on the progress card while [block] runs. */
    private suspend fun track(tracker: Tracker, verb: String, block: suspend () -> Unit) = coroutineScope {
        val ticker = launch {
            while (true) {
                val now = tracker.snapshot()
                val text = if (now.files.none { it.step < Step.Checking }) "Checking that everything is free..."
                    else if (now.files.any { it.step == Step.Preparing }) "Waiting for Google to prepare ${now.files.count { it.step >= Step.Checking } + 1} of ${now.files.size}"
                    else "$verb ${minOf(now.files.count { it.step >= Step.Checking } + 1, now.files.size)} of ${now.files.size}"
                state = state.copy(status = Status.Working(text, now))
                delay(300)
            }
        }
        try { block() } finally { ticker.cancel() }
    }

    /** Up to about 500 MB of items that fit on the phone. */
    fun nextRound(): List<CloudItem> {
        val done = state.moved.mapTo(mutableSetOf()) { it.old.mediaKey }
        val room = (workspace.freeBytes() - 1_000_000_000) / 2 // a zipped original needs its size twice
        var total = 0L
        return state.found.orEmpty().filter { it.mediaKey !in done && it.mediaKey !in skipped && it.size in 1..room }
            .takeWhile { item -> (total == 0L || total + item.size <= 500_000_000).also { total += item.size } }.take(100)
    }

    /** Null if the new copy isn't exactly what it should be. */
    private suspend fun move(item: CloudItem, uploader: PhotosUploader, row: Tracker.Row): Moved? {
        row.step = Step.Preparing
        val url = web!!.originalUrl(item.mediaKey) // Google zips videos first, which can take a minute
        row.step = Step.Downloading
        val media = workspace.fetch(url, item) { row.bytes = it }
        row.earlier = item.size
        row.bytes = 0
        row.step = Step.Uploading
        val new = uploader.upload(media) { row.bytes = it }
        row.step = Step.Checking
        if (new.mediaKey == item.mediaKey) return null
        val details = web!!.details(new.mediaKey) ?: return null
        val sameDate = abs(details.takenMillis - item.takenMillis) < 120_000 // or a date fixed in Google Photos would be lost
        if (isFree(new.mediaKey, media.size) == true && sameDate) {
            val shared = web!!.belongings(listOf(item.mediaKey))[item.mediaKey]?.albums.orEmpty().any { it.shared }
            return Moved(item, new.mediaKey, shared)
        }
        if (!new.alreadyThere) web!!.trash(listOf(details.dedupKey)) // the bad copy made just now, not the original
        return null
    }

    /** Puts new copies in the old ones' albums and favorites. Returns the items Google confirms this worked for. */
    private suspend fun carryOver(items: List<Moved>): List<Moved> {
        val old = web!!.belongings(items.map { it.old.mediaKey })
        val readable = items.filter { it.old.mediaKey in old }
        fun of(m: Moved) = old.getValue(m.old.mediaKey)
        val (need, nothing) = readable.partition { of(it).ownAlbums.isNotEmpty() || of(it).favorite }
        if (need.isEmpty()) return nothing
        var new = web!!.belongings(need.map { it.newKey })
        need.flatMap { m -> of(m).ownAlbums.map { it to m.newKey } }.groupBy({ it.first }, { it.second })
            .forEach { (album, keys) -> web!!.addToAlbum(album, keys) }
        need.filter { of(it).favorite }.mapNotNull { new[it.newKey]?.dedupKey }.takeIf { it.isNotEmpty() }?.let { web!!.favorite(it) }
        fun done(m: Moved) = new[m.newKey].let { it != null && it.ownAlbums.containsAll(of(m).ownAlbums) && (it.favorite || !of(m).favorite) }
        repeat(5) { // Google can take a few seconds to show it
            new = web!!.belongings(need.map { it.newKey })
            if (need.all(::done)) return readable
            delay(3000)
        }
        return nothing + need.filter(::done)
    }

    /** Moves the old copies to Trash, after checking each new copy once more and giving it the old one's albums. */
    fun trashOld(items: List<Moved>) = work("Checking the new copies...") {
        val info = web!!.info(items.flatMap { listOf(it.old.mediaKey, it.newKey) })
        val ready = items.filter { m ->
            info[m.newKey].let { it?.takesUpSpace == false && it.original } && info[m.old.mediaKey]?.takesUpSpace == true
        }
        if (ready.isEmpty()) throw SiteException("Couldn't confirm the new copies, so nothing was trashed.")
        doing("Keeping albums and favorites...")
        val safe = carryOver(ready)
        if (safe.isEmpty()) throw SiteException("Couldn't copy the albums and favorites, so nothing was trashed. Try again.")
        doing("Moving ${count(safe.size)} to Trash...")
        web!!.trash(safe.map { it.old.dedupKey })
        val gone = safe.mapTo(mutableSetOf()) { it.old.mediaKey }
        state = state.copy(moved = state.moved.filter { it.old.mediaKey !in gone }, found = state.found?.filter { it.mediaKey !in gone })
        val stayed = ready.size - safe.size
        Status.Done("${count(safe.size)} moved to Trash. You can restore them there for 60 days." +
            if (stayed > 0) " ${count(stayed)} stayed, because the albums or favorites couldn't be copied. Try again later." else "",
            "${sizeText(safe.sumOf { it.old.spaceTaken })} freed up")
    }

    private var lookedForUpdate: Instant? = null

    /** Looks for a newer version at most once a day. Without internet, it just tries again next time. */
    fun lookForUpdate(): Job? {
        if (lookedForUpdate?.let { Clock.System.now() - it < 1.days } == true) return null
        return scope.launch {
            try {
                val update = findUpdate(http, version)
                lookedForUpdate = Clock.System.now()
                state = state.copy(update = update)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun batteryLimited(limited: Boolean) { state = state.copy(batteryLimited = limited) }

    fun problem(text: String) { if (!state.busy) state = state.copy(status = Status.Problem(text)) }

    private fun count(n: Int) = if (n == 1) "1 item" else "$n items"

    private fun doing(text: String) { state = state.copy(status = Status.Working(text)) }

    private var job: Job? = null

    /** Stops after the current step. Files that already arrived stay in Google Photos. */
    fun stop() { job?.cancel() }

    /** Clears the last result. */
    fun dismiss() { if (!state.busy) state = state.copy(status = Status.Idle) }

    private fun problem(e: Exception) = Status.Problem(when (e) {
        is SignInException, is UploadException, is SiteException -> e.message.orEmpty()
        else -> "That didn't work (${e::class.simpleName}). Check your internet and try again."
    })

    private fun work(text: String, block: suspend () -> Status.Done?): Job? {
        if (state.busy) return null
        doing(text)
        job = scope.launch {
            val end = try {
                block() ?: Status.Idle
            } catch (e: CancellationException) {
                state = state.copy(status = Status.Done("Files that finished are safe in Google Photos.", "Stopped"))
                throw e
            } catch (e: Exception) {
                problem(e)
            }
            state = state.copy(status = end)
        }
        return job
    }
}
