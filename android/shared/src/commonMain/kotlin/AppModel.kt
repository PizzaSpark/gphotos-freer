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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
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

    /** Copies waiting for review, so a long copy isn't lost when the phone closes the app. */
    fun copies(email: String): List<Copied>
    fun addCopy(email: String, copy: Copied)
    fun saveCopies(email: String, copies: List<Copied>)
    var options: Options
}

/** What's remembered of a [Moved]. */
data class Copied(val oldKey: String, val newKey: String, val shared: Boolean)

/** A file the user picked. [read] gives its exact size and hash, reporting the bytes read so far. */
class PickedFile(val name: String, val size: Long, val id: String? = null, val read: suspend (onRead: (Long) -> Unit) -> LocalMedia)

/** Room on the phone for the originals being copied. */
interface Workspace {
    fun freeBytes(): Long

    /** Whether the internet is free to use, like most Wi-Fi. */
    fun onWifi(): Boolean

    /** How many files at once suits this phone right now. */
    fun advice(): Advice

    /** Downloads an original and adds the [Marker]. Fails unless its size is exactly right. */
    suspend fun fetch(url: String, item: CloudItem, onBytes: (Long) -> Unit): LocalMedia

    suspend fun picture(url: String): ImageBitmap?
    fun clear(item: CloudItem)
    fun clearAll()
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
    val skipped: Map<String, String> = emptyMap(), // couldn't be copied, and why; not tried again until the next search
    val options: Options = Options(),
    val advice: Advice = Advice(4, "you're on Wi-Fi"),
    val check: FreeCheck = FreeCheck.Unknown,
    val status: Status = Status.Idle,
    val backups: List<BackupSettings> = emptyList(), // of all accounts
    val batteryLimited: Boolean = false, // the phone may stop the app in the background
    val update: Update? = null,
    val folders: List<BackupFolder>? = null, // while choosing what to back up
    val once: Boolean = false, // the folders are for uploading now, not for automatic backup
) {
    val busy get() = status is Status.Working
    val backup get() = backups.find { it.email == email }

    /** Found items that still need a copy. */
    val left: List<CloudItem> get() {
        val done = moved.mapTo(mutableSetOf()) { it.old.mediaKey }
        return found.orEmpty().filter { it.mediaKey !in done && it.mediaKey !in skipped && it.size > 0 }
    }

    /** What the next copy does. */
    val next: List<CloudItem> get() = options.pick(left)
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
    private var waiting: String? = null // shown instead of the progress text while copying can't go on
    private var checked: TimeMark? = null // when Google was last asked whether uploads are free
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
        previews.clear()
        state = HomeState(store.emails(), account?.email, pictures(), account?.let { store.storage(it.email) }, state.refreshing, status = state.status, backups = library.backups, batteryLimited = state.batteryLimited, update = state.update, options = store.options, advice = workspace.advice())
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
        val items = found.filter { !it.live }
        state = state.copy(found = items, moved = earlierCopies(items), skipped = emptyMap(), advice = workspace.advice())
        null
    }

    /** Copies made before, as long as Google still has them for free. */
    private suspend fun earlierCopies(found: List<CloudItem>): List<Moved> {
        val items = found.associateBy { it.mediaKey }
        val saved = store.copies(account!!.email).filter { it.oldKey in items }.distinctBy { it.oldKey }
        if (saved.isEmpty()) return emptyList()
        val info = web!!.info(saved.map { it.newKey })
        return saved.filter { info[it.newKey].let { i -> i?.takesUpSpace == false && i.original } }
            .map { Moved(items.getValue(it.oldKey), it.newKey, it.shared) }.also(::remember)
    }

    private fun remember(moved: List<Moved>) = store.saveCopies(account!!.email, moved.map { Copied(it.old.mediaKey, it.newKey, it.shared) })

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
            checked = TimeSource.Monotonic.markNow()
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
        if (state.check != FreeCheck.Free || checked?.let { it.elapsedNow() < 10.minutes } != true) { // Google could end it any day
            doing("Checking that uploads are free...")
            checkFreeNow()
        }
        if (state.check != FreeCheck.Free) throw UploadException("Uploads aren't free any more, so nothing was uploaded.")
    }

    /** Uploads files, but only while uploads are still free. */
    fun upload(files: List<PickedFile>) = work("Checking that uploads are free...") { uploadAll(files) }

    /** Lists the phone's folders, so the user can choose what to back up. */
    fun chooseFolders(once: Boolean = false) = work("Looking at your folders...") { state = state.copy(folders = library.folders(), once = once); null }

    /** Uploads everything in some folders, without turning on automatic backup. Google skips what it already has. */
    fun uploadFolders(folders: List<BackupFolder>): Job? {
        state = state.copy(folders = null)
        return work("Looking at your folders...") {
            uploadAll(library.newFiles(BackupSettings(state.email!!, folders.associate { it.id to it.label }), all = true))
        }
    }

    fun setOptions(options: Options) {
        store.options = options
        state = state.copy(options = options)
    }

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
                    state = state.copy(found = before.found, moved = before.moved, skipped = before.skipped) // copies waiting for review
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
        if (files.isEmpty()) return Status.Done("There are no photos or videos there.", "Nothing to upload")
        requireFree()
        val uploader = PhotosUploader(http, account!!)
        val tracker = Tracker(files.map { it.name to it.size })
        val new = mutableMapOf<String, Pair<Tracker.Row, Long>>() // by media key, with the uploaded size
        val email = account!!.email
        val before = mutableMapOf<String, Tracker.Row>() // by media key: Google already had these
        val online = Connection(workspace.onWifi(), uploader::reach)
        track(tracker, "Uploading") {
            coroutineScope {
                var sending = true
                launch { confirmFree(new, online) { sending } }
                atOnce(files.zip(tracker.rows), { it.first.size }) { (file, row) ->
                    val (media, result) = send(file, row, uploader, online) ?: return@atOnce
                    row.step = if (result.alreadyThere) Step.AlreadyThere else Step.Checking
                    if (result.alreadyThere) before[result.mediaKey] = row else new[result.mediaKey] = row to media.size
                    file.id?.let { library.markDone(email, it) }
                }
                sending = false
            }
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

    /** Null if the file can't be uploaded. When the internet is the problem, waits for it and tries again. */
    private suspend fun send(file: PickedFile, row: Tracker.Row, uploader: PhotosUploader, online: Connection): Pair<LocalMedia, UploadResult>? {
        var tries = 0
        while (true) {
            row.bytes = 0
            online.needWifi()
            val before = online.waits
            val problem = try {
                row.step = Step.Reading
                val media = file.read {}
                row.size = media.size
                row.step = Step.Uploading
                return media to uploader.upload(media) { row.bytes = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInException) {
                throw e
            } catch (e: Exception) {
                e
            }
            if (!online.wait(before) && (problem is UploadException || ++tries == 2)) {
                row.why = why(problem)
                row.step = Step.Failed
                return null
            }
        }
    }

    /** Asks Google about new uploads together while more are [sending]. Stops everything as soon as one takes up space. */
    private suspend fun confirmFree(new: Map<String, Pair<Tracker.Row, Long>>, online: Connection, sending: () -> Boolean) {
        var last = 0 // tries after everything was sent
        while (last < 10) {
            val waiting = new.filterValues { it.first.step == Step.Checking }
            if (waiting.isEmpty() && !sending()) return
            if (!sending()) last++
            if (waiting.isNotEmpty()) {
                val before = online.waits
                val info = try {
                    web!!.info(waiting.keys.toList())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SignInException) {
                    throw e
                } catch (_: Exception) {
                    if (online.wait(before)) last = 0
                    emptyMap()
                }
                val charged = info.filterValues { it.takesUpSpace == true }
                if (charged.isNotEmpty()) {
                    state = state.copy(check = FreeCheck.NotFree)
                    throw UploadException("Uploading stopped, because Google counted ${count(charged.size)} (${sizeText(charged.values.sumOf { it.size })}) towards your storage. " +
                        "The first is ${waiting.getValue(charged.keys.first()).first.name}.")
                }
                info.forEach { (key, i) -> waiting[key]?.let { (row, size) -> if (i.takesUpSpace == false && i.original && i.size == size) row.step = Step.Done } }
            }
            delay(if (sending()) 2000 else 1500)
        }
    }

    /** Re-uploads what was found for free, several items at once. Nothing is trashed until [trashOld]. */
    fun moveAll() = work("Checking that uploads are free...") {
        requireFree()
        val items = state.next
        if (items.isEmpty()) return@work Status.Done("Nothing left that can be copied.")
        val tracker = Tracker(items.map { it.name to it.size }, passes = 2)
        val run = Copying(PhotosUploader(http, account!!), Connection(workspace.onWifi()) { web!!.info(listOf(items.first().mediaKey)) })
        try {
            track(tracker, "Copying") {
                try { coroutineScope {
                    val checking = launch { run.check() }
                    // A zipped original needs its size twice.
                    fun fits(bytes: Long) = bytes <= (workspace.freeBytes() - 1_000_000_000) / 2
                    atOnce(items.zip(tracker.rows), { it.first.size }, ::fits) { (item, row) ->
                        if (fits(item.size)) run.copy(item, row)
                        else { row.step = Step.Failed; row.why = "needs more free space on this phone"; run.tooBig++ }
                    }
                    run.uploaded.close()
                    checking.join()
                } } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    run.trashCharged()
                    throw e
                }
            }
        } finally {
            workspace.clearAll()
        }
        val done = tracker.rows.count { it.step == Step.Done }
        val failed = items.size - done - run.tooBig
        Status.Done(listOfNotNull(
            "${count(done)} copied for free." + if (done > 0) " Next, review them." else "",
            "${count(failed)} couldn't be copied and stayed as they were.".takeIf { failed > 0 },
            "${count(run.tooBig)} need more free space on this phone.".takeIf { run.tooBig > 0 },
        ).joinToString(" "), if (done > 0) "Copies ready" else "Nothing copied")
    }

    /**
     * Runs [block] for several items at once, as many as the user chose. Up to about 500 MB together, so big
     * videos go one at a time. [fits]: whether the phone has room for this many bytes.
     */
    private suspend fun <T> atOnce(items: List<T>, size: (T) -> Long, fits: (Long) -> Boolean = { true }, block: suspend (T) -> Unit) = coroutineScope {
        val rest = items.iterator()
        val turn = Mutex()
        var active = 0L
        val advice = workspace.advice() // the internet may have changed since the last look
        state = state.copy(advice = advice)
        repeat(minOf(state.options.atOnce ?: advice.atOnce, items.size)) {
            launch {
                while (true) {
                    val item = turn.withLock {
                        if (!rest.hasNext()) return@launch
                        rest.next().also {
                            while (active > 0 && (active + size(it) > 500_000_000 || !fits(active + size(it)))) delay(200)
                            active += size(it)
                        }
                    }
                    try { block(item) } finally { active -= size(item) }
                }
            }
        }
    }

    /** One run of [moveAll]: files are copied side by side, and Google is asked about the new copies in groups. */
    private inner class Copying(private val uploader: PhotosUploader, private val online: Connection) {
        inner class New(val item: CloudItem, val row: Tracker.Row, val key: String, val size: Long, val alreadyThere: Boolean) { var asked = 0 }
        val uploaded = Channel<New>(Channel.UNLIMITED)
        private val unchecked = mutableSetOf<String>() // copies made just now that nobody has looked at yet
        var tooBig = 0
        private var inARow = 0

        /** Downloads and uploads one item. When the internet is the problem, waits for it and tries again. */
        suspend fun copy(item: CloudItem, row: Tracker.Row) {
            var tries = 0
            while (true) {
                row.earlier = 0
                row.bytes = 0
                online.needWifi()
                val before = online.waits
                val problem = try {
                    row.step = Step.Preparing
                    val url = web!!.originalUrl(item.mediaKey) // Google zips videos first, which can take a minute
                    row.step = Step.Downloading
                    val media = workspace.fetch(url, item) { row.bytes = it }
                    row.earlier = item.size
                    row.bytes = 0
                    row.step = Step.Uploading
                    val new = uploader.upload(media) { row.bytes = it }
                    row.step = Step.Checking
                    if (new.mediaKey == item.mediaKey) skip(item, row, "Google sees the copy as the same file")
                    else {
                        if (!new.alreadyThere) unchecked += new.mediaKey
                        uploaded.send(New(item, row, new.mediaKey, media.size, new.alreadyThere))
                    }
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SignInException) {
                    throw e
                } catch (e: Exception) {
                    e
                } finally {
                    workspace.clear(item)
                }
                if (!online.wait(before) && (problem is UploadException || ++tries == 2)) return skip(item, row, why(problem))
            }
        }

        private fun skip(item: CloudItem, row: Tracker.Row, why: String) {
            row.why = why
            row.step = Step.Failed
            state = state.copy(skipped = state.skipped + (item.mediaKey to why))
            if (++inARow == 20) throw UploadException("20 files in a row couldn't be copied, so it stopped. They were left as they were. Try the rest later.")
        }

        /** Only copies that Google confirms are complete, original quality, free and on the right day count as done. */
        suspend fun check() {
            val waiting = mutableListOf<New>()
            while (true) {
                if (waiting.isEmpty()) waiting += uploaded.receiveCatching().getOrNull() ?: return
                delay(1000) // so more can join
                while (true) waiting += uploaded.tryReceive().getOrNull() ?: break
                val before = online.waits
                var old = emptyMap<String, Belongings>()
                val info = try {
                    val answer = web!!.info(waiting.map { it.key })
                    old = web!!.belongings(waiting.filter { it.good(answer) == true }.map { it.item.mediaKey })
                    answer
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SignInException) {
                    throw e
                } catch (_: Exception) {
                    if (!online.wait(before)) waiting.forEach { it.asked++ }
                    emptyMap<String, ItemInfo>()
                }
                for (new in waiting.toList()) {
                    val good = new.good(info)
                    if (good == null && info.isEmpty() && new.asked < 15) continue
                    if (good == null && ++new.asked < 15) continue
                    waiting -= new
                    unchecked -= new.key
                    if (good == true) keep(new, old[new.item.mediaKey]) else drop(new, info[new.key])
                }
                if (waiting.isNotEmpty()) delay(1500)
            }
        }

        /** When copying stops early, new copies that turned out to use storage don't stay behind. */
        suspend fun trashCharged() {
            if (unchecked.isEmpty()) return
            try {
                val charged = web!!.info(unchecked.toList()).filterValues { it.takesUpSpace == true }.keys
                if (charged.isNotEmpty()) web!!.trash(web!!.belongings(charged.toList()).values.map { it.dedupKey })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {} // the reason it stopped matters more
        }

        /** Null while Google hasn't decided. */
        private fun New.good(info: Map<String, ItemInfo>): Boolean? {
            val i = info[key] ?: return null
            if (i.takesUpSpace == null || i.size != size) return null
            // The date can differ if it was fixed in Google Photos; the copy would lose that.
            return !i.takesUpSpace && i.original && abs(i.takenMillis - item.takenMillis) < 120_000
        }

        private fun keep(new: New, old: Belongings?) {
            val moved = Moved(new.item, new.key, old?.albums.orEmpty().any { it.shared })
            store.addCopy(account!!.email, Copied(new.item.mediaKey, new.key, moved.shared))
            state = state.copy(moved = state.moved + moved)
            new.row.step = Step.Done
            inARow = 0
        }

        private suspend fun drop(new: New, info: ItemInfo?) {
            val free = info?.takesUpSpace == false && info.original
            if (!new.alreadyThere) web!!.details(new.key)?.let { web!!.trash(listOf(it.dedupKey)) } // the bad copy made just now, not the original
            skip(new.item, new.row, if (free) "its date was changed in Google Photos" else "Google didn't confirm the copy is free")
            if (!free) {
                state = state.copy(check = FreeCheck.Unknown)
                requireFree() // stops everything if uploads aren't free any more
            }
        }
    }

    /**
     * What long work does when the internet goes away: everyone waits together, for up to half an hour.
     * Work that started on Wi-Fi never goes on with mobile data. [ask] fails when Google can't be reached.
     */
    private inner class Connection(private val wifi: Boolean, private val ask: suspend () -> Unit) {
        var waits = 0
            private set
        private val one = Mutex()

        suspend fun needWifi() { if (wifi && !workspace.onWifi()) wait(waits) }

        /** Call after a problem. Returns whether the internet was the reason, so trying again makes sense. */
        suspend fun wait(before: Int): Boolean = one.withLock {
            if (waits != before) return@withLock true
            if (ready()) return@withLock false
            fun missing() = if (wifi && !workspace.onWifi()) "Wi-Fi" else "internet"
            try {
                repeat(60) {
                    waiting = if (missing() == "Wi-Fi") "Waiting for Wi-Fi..." else "Waiting for the internet..."
                    delay(30_000)
                    if (ready()) {
                        waits++
                        return@withLock true
                    }
                }
            } finally {
                waiting = null
            }
            throw UploadException("There was no ${missing()} for half an hour, so it stopped. Everything that finished is safe. Do the rest when you're back online.")
        }

        private suspend fun ready() = (!wifi || workspace.onWifi()) && try {
            ask()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignInException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun why(e: Exception) = (e as? UploadException ?: e as? SiteException)?.message?.trimEnd('.')?.replaceFirstChar(Char::lowercase) ?: "it didn't work"

    /** Shows [tracker] on the progress card while [block] runs. */
    private suspend fun track(tracker: Tracker, verb: String, block: suspend () -> Unit) = coroutineScope {
        val ticker = launch {
            while (true) {
                val now = tracker.snapshot()
                val text = waiting ?: if (now.files.none { it.step < Step.Checking }) "Checking that everything is free..."
                    else if (now.files.filter { it.step in Step.Reading..Step.Uploading }.let { a -> a.isNotEmpty() && a.all { it.step == Step.Preparing } }) "Waiting for Google to prepare ${now.files.count { it.step >= Step.Checking } + 1} of ${now.files.size}"
                    else "$verb ${minOf(now.files.count { it.step >= Step.Checking } + 1, now.files.size)} of ${now.files.size}"
                state = state.copy(status = Status.Working(text, now))
                delay(300)
            }
        }
        try { block() } finally { ticker.cancel() }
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
        var confirmed = 0
        val gone = mutableListOf<Moved>()
        for (part in items.chunked(100)) { // so a problem halfway only affects the part it's in
            val info = web!!.info(part.flatMap { listOf(it.old.mediaKey, it.newKey) })
            val ready = part.filter { m ->
                info[m.newKey].let { it?.takesUpSpace == false && it.original } && info[m.old.mediaKey]?.takesUpSpace == true
            }
            confirmed += ready.size
            if (ready.isEmpty()) continue
            doing("Keeping albums and favorites..." + if (items.size > 100) " ${gone.size} of ${items.size} done." else "")
            val safe = carryOver(ready)
            if (safe.isEmpty()) continue
            doing("Moving ${count(safe.size)} to Trash...")
            web!!.trash(safe.map { it.old.dedupKey })
            gone += safe
            val keys = safe.mapTo(mutableSetOf()) { it.old.mediaKey }
            state = state.copy(moved = state.moved.filter { it.old.mediaKey !in keys }, found = state.found?.filter { it.mediaKey !in keys })
            remember(state.moved)
        }
        if (confirmed == 0) throw SiteException("Couldn't confirm the new copies, so nothing was trashed.")
        if (gone.isEmpty()) throw SiteException("Couldn't copy the albums and favorites, so nothing was trashed. Try again.")
        val stayed = confirmed - gone.size
        val unsure = items.size - confirmed
        Status.Done(listOfNotNull(
            "${count(gone.size)} moved to Trash. You can restore them there for 60 days.",
            "${count(stayed)} stayed, because the albums or favorites couldn't be copied. Try again later.".takeIf { stayed > 0 },
            "${count(unsure)} stayed, because the new copy couldn't be confirmed. Look again to copy them once more.".takeIf { unsure > 0 },
        ).joinToString(" "), "${sizeText(gone.sumOf { it.old.spaceTaken })} freed up")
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
