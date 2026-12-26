package com.seanti.gphotosfreer

import androidx.compose.ui.graphics.ImageBitmap
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Google Photos with canned answers. */
private class FakePage(val answers: Map<String, String>, val answer: (String) -> String? = { null }) : WebPage {
    val asked = mutableListOf<String>()
    private var result = "null"
    override suspend fun open(url: String) {}
    override suspend fun signOut() {}
    override suspend fun url() = "https://photos.google.com/"
    override suspend fun eval(js: String): String {
        if ("WIZ_global_data" in js) return "\"a@gmail.com\""
        if ("Promise.resolve" in js) {
            asked += js
            result = answer(js) ?: answers.entries.firstOrNull { it.key in js }?.value ?: "null"
        }
        return when {
            "!== undefined" in js || js.startsWith("typeof gpf") -> "true"
            js.startsWith("window.__call") && "=" !in js -> """{"value":$result}"""
            else -> "1"
        }
    }
}

private class FakeStore(override var last: String?) : AccountStore {
    var copies = emptyList<Copied>()
    override fun copies(email: String) = copies
    override fun addCopy(email: String, copy: Copied) { copies = copies + copy }
    override fun saveCopies(email: String, copies: List<Copied>) { this.copies = copies }
    override fun emails() = listOf("a@gmail.com", "b@gmail.com")
    override fun load(email: String) = if (email !in emails()) null else "Email=$email&androidId=1&Token=t"
    override fun save(email: String, signIn: String) {}
    override fun remove(email: String) {}
    override fun picture(email: String): ImageBitmap? = null
    override fun savePicture(email: String, image: ByteArray) {}
    override fun storage(email: String): Storage? = null
    override fun saveStorage(email: String, storage: Storage) {}
}

private open class NoWorkspace : Workspace {
    override suspend fun picture(url: String) = null
    override fun freeBytes() = 5_000_000_000
    override fun onWifi() = true
    override suspend fun fetch(url: String, item: CloudItem, onBytes: (Long) -> Unit): LocalMedia = error("not used")
    override fun clear() {}
}

private class FakeLibrary(override var backups: List<BackupSettings> = emptyList()) : PhoneLibrary {
    val looked = mutableListOf<Pair<String, Set<String>>>()
    override suspend fun folders() = emptyList<BackupFolder>()
    override suspend fun cover(folder: String): ImageBitmap? = null
    override suspend fun newFiles(settings: BackupSettings) = emptyList<PickedFile>().also { looked += settings.email to settings.folders.keys }
    override fun markDone(email: String, id: String) {}
    override fun timeNow() = "now"
}

@OptIn(ExperimentalCoroutinesApi::class)
class ModelTest {
    private fun TestScope.model(page: WebPage, library: PhoneLibrary = FakeLibrary(), store: AccountStore = FakeStore("a@gmail.com"), workspace: Workspace = NoWorkspace(),
        http: HttpClient = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })) = AppModel(
        this, http, store, workspace, library,
        site = { PhotosSite(page, it, "") }, sha1 = { ByteArray(20) }, version = "1.1.0",
    )
    private fun old(n: Int) = CloudItem("old$n", "dedup$n", "IMG_$n.jpg", 10, 10, 0, true)
    private fun info(key: String, takes: String, original: Boolean = true) =
        """"$key":{"name":"x","size":10,"takesUpSpace":$takes,"original":$original}"""

    @Test
    fun trashesOnlyOldCopiesWhoseNewCopyIsFreeAndOriginal() = runTest {
        val page = FakePage(mapOf("spaceInfo" to "{" + listOf(
            info("old1", "true"), info("new1", "false"),          // fine
            info("old2", "true"), info("new2", "true"),           // the new copy takes up space
            info("old3", "true"),                                 // the new copy is missing
            info("old4", "true"), info("new4", "false", false),   // the new copy lost quality
            info("old5", "true"), info("new5", "null"),           // Google hasn't decided
        ).joinToString() + "}", "belongings" to """{"old1":{"albums":[],"favorite":false,"dedupKey":"dedup1"}}"""))
        val model = model(page)
        model.trashOld((1..5).map { Moved(old(it), "new$it") })
        advanceUntilIdle()
        assertEquals(listOf("""gpf.trash(["dedup1"])"""), page.asked.filter { "gpf.trash" in it }.map { "gpf.trash(" + it.substringAfter("gpf.trash(").substringBefore(")") + ")" })
        assertIs<Status.Done>(model.state.status)
    }

    @Test
    fun trashesNothingWhenGoogleAnswersNothing() = runTest {
        val page = FakePage(mapOf("spaceInfo" to "{}"))
        val model = model(page)
        model.trashOld(listOf(Moved(old(1), "new1")))
        advanceUntilIdle()
        assertTrue(page.asked.none { "gpf.trash" in it })
        assertIs<Status.Problem>(model.state.status)
    }

    /** Google with albums: old1 is a favorite in Trip and a shared album, old2 is in Best, old3 can't be read, old4 is in none. */
    private fun albumPage(broken: String? = null): FakePage {
        val albums = mutableMapOf("old1" to mutableSetOf("Trip", "Shared"), "old2" to mutableSetOf("Best"), "old4" to mutableSetOf())
        val favorites = mutableSetOf("old1")
        for (n in 1..4) albums["new$n"] = mutableSetOf()
        fun keys(js: String, call: String) = Regex("\"([^\"]+)\"").findAll(js.substringAfter("$call(").substringBefore(")")).map { it.groupValues[1] }.toList()
        return FakePage(mapOf("spaceInfo" to "{" + (1..4).joinToString { info("old$it", "true") + "," + info("new$it", "false") } + "}")) { js ->
            when {
                "gpf.belongings" in js -> keys(js, "gpf.belongings").filter { it in albums }.joinToString(",", "{", "}") { k ->
                    val list = albums.getValue(k).joinToString { """{"key":"$it","title":"$it","shared":${it == "Shared"}}""" }
                    """"$k":{"albums":[$list],"favorite":${k in favorites},"dedupKey":"d-$k"}"""
                }
                "gpf.addToAlbum" in js -> keys(js, "gpf.addToAlbum").let { if (it[0] != broken) it.drop(1).forEach { k -> albums.getValue(k) += it[0] }; "null" }
                "gpf.favorite" in js -> { favorites += keys(js, "gpf.favorite").map { it.removePrefix("d-") }; "null" }
                else -> null
            }
        }
    }

    private fun FakePage.calls(name: String) = asked.filter { "gpf.$name(" in it }.map { it.substringAfter("gpf.$name(").substringBefore(")") }

    @Test
    fun newCopiesJoinTheAlbumsBeforeTheOldOnesGo() = runTest {
        val page = albumPage()
        val model = model(page)
        model.trashOld((1..4).map { Moved(old(it), "new$it") })
        advanceUntilIdle()
        assertEquals(listOf(""""Trip", ["new1"]""", """"Best", ["new2"]"""), page.calls("addToAlbum")) // never the shared one
        assertEquals(listOf("""["d-new1"]"""), page.calls("favorite"))
        assertEquals(listOf("""["dedup1","dedup2","dedup4"]"""), page.calls("trash"))
        assertTrue("1 item stayed" in assertIs<Status.Done>(model.state.status).text)
    }

    @Test
    fun oldCopyStaysWhenItsAlbumCannotBeCopied() = runTest {
        val page = albumPage(broken = "Best")
        val model = model(page)
        model.trashOld((1..2).map { Moved(old(it), "new$it") })
        advanceUntilIdle()
        assertEquals(listOf("""["dedup1"]"""), page.calls("trash"))
        model.trashOld(listOf(Moved(old(2), "new2")))
        advanceUntilIdle()
        assertEquals(1, page.calls("trash").size)
        assertIs<Status.Problem>(model.state.status)
    }

    /** Google with [count] old items. [charged]: copies of these turn out to take up space. */
    private class Move(count: Int, private val charged: Set<String> = emptySet()) : NoWorkspace() {
        var online = true
        var wifi = true
        var free = 5_000_000_000
        var uploadsFree = true
        var beforeFetch: (Int) -> Unit = {}
        val fetched = mutableListOf<Int>()
        val store = FakeStore("a@gmail.com")
        val page = FakePage(emptyMap()) { js ->
            fun keys(call: String) = Regex("\"([^\"]+)\"").findAll(js.substringAfter("$call(").substringBefore(")")).map { it.groupValues[1] }.toList()
            when {
                "gpf.scan()" in js -> """{"found":[${(1..count).joinToString { """{"mediaKey":"old$it","dedupKey":"dedup$it","name":"IMG_$it.jpg","size":10,"spaceTaken":10,"taken":0,"owned":true}""" }}]}"""
                "gpf.spaceInfo" in js -> {
                    check(online) { "offline" }
                    keys("gpf.spaceInfo").joinToString(",", "{", "}") { """"$it":{"name":"x","size":${if (it == "check") testImage().size else 10},"takesUpSpace":${it.startsWith("old") || it in charged || (it == "check" && !uploadsFree)},"original":true}""" }
                }
                "gpf.originalUrl" in js -> "\"https://photos.google.com/file\""
                "'VrseUb'" in js -> """{"key":"d","taken":0}"""
                "gpf.belongings" in js -> keys("gpf.belongings").joinToString(",", "{", "}") { """"$it":{"albums":[],"favorite":false,"dedupKey":"d-$it"}""" }
                else -> null
            }
        }
        val http = HttpClient(MockEngine { request ->
            val body = request.body.toByteArray().decodeToString()
            when {
                "auth" in request.url.encodedPath -> respond("Auth=x\nExpiry=99999999999")
                "upload_id" in request.url.parameters.names() -> respond("receipt")
                "uploadmedia" in request.url.encodedPath -> respond("", headers = headersOf("X-GUploader-UploadID", "1"))
                "16538846908252377752" in request.url.encodedPath -> {
                    val key = Regex("IMG_(\\d+)").find(body)?.let { "new" + it.groupValues[1] } ?: "check"
                    respond(ProtoWriter().apply { message(1) { message(3) { string(1, key) } } }.toByteArray())
                }
                else -> respond("")
            }
        })
        override fun freeBytes() = free
        override fun onWifi() = wifi
        override suspend fun fetch(url: String, item: CloudItem, onBytes: (Long) -> Unit): LocalMedia {
            val n = item.name.filter { it.isDigit() }.toInt()
            beforeFetch(n)
            if (!online) error("connection lost")
            fetched += n
            return object : LocalMedia {
                override val name = item.name
                override val size = 10L
                override val modifiedSeconds = 0L
                override suspend fun sha1() = ByteArray(20)
                override fun open() = ByteReadChannel(ByteArray(10))
            }
        }
    }

    private fun TestScope.model(move: Move) = model(move.page, store = move.store, workspace = move, http = move.http)
    private val AppModel.copied get() = state.moved.map { it.newKey }

    @Test
    fun copiesEverythingInOneGoAndRemembersIt() = runTest {
        val move = Move(250)
        val model = model(move)
        model.scan()!!.join()
        model.moveAll()!!.join()
        assertEquals((1..250).map { "new$it" }, model.copied)
        assertEquals("250 items copied for free. Next, review them.", assertIs<Status.Done>(model.state.status).text)
        assertTrue(move.page.calls("trash").all { it == """["d"]""" }) // only the test picture

        val restarted = model(move)
        restarted.scan()!!.join()
        assertEquals(250 to 0, restarted.state.moved.size to restarted.state.left.size)
        restarted.trashOld(restarted.state.moved)!!.join()
        assertEquals(3, move.page.calls("trash").count { "dedup" in it }) // 100, 100, 50
        assertEquals(0 to 0, restarted.state.moved.size to move.store.copies.size)
    }

    @Test
    fun waitsForTheInternetAndGoesOn() = runTest {
        val move = Move(4)
        val model = model(move)
        model.scan()!!.join()
        var dropped = false
        var shown = ""
        move.beforeFetch = { if (it == 2 && !dropped) { dropped = true; move.online = false; launch { delay(300_000); shown = (model.state.status as Status.Working).text; move.online = true } } }
        model.moveAll()!!.join()
        assertEquals("Waiting for the internet...", shown)
        assertEquals(listOf("new1", "new2", "new3", "new4"), model.copied)
        assertEquals(emptySet(), model.state.skipped)
    }

    @Test
    fun neverGoesOnWithMobileData() = runTest {
        val move = Move(3)
        val model = model(move)
        model.scan()!!.join()
        move.beforeFetch = { if (it == 1) move.wifi = false }
        model.moveAll()!!.join()
        assertEquals(listOf(1), move.fetched)
        assertEquals(listOf("new1"), model.copied)
        assertTrue("no Wi-Fi" in assertIs<Status.Problem>(model.state.status).text)
        assertEquals(2, model.state.left.size) // still there to copy later
        move.beforeFetch = {}
        model.moveAll()!!.join() // started on mobile data on purpose
        assertEquals(3, model.copied.size)
    }

    @Test
    fun stopsWhenUploadsStopBeingFree() = runTest {
        val move = Move(5, charged = setOf("new2"))
        val model = model(move)
        model.scan()!!.join()
        move.beforeFetch = { if (it == 2) move.uploadsFree = false }
        model.moveAll()!!.join()
        assertEquals(listOf(1, 2), move.fetched)
        assertEquals(listOf("new1"), model.copied)
        assertTrue("aren't free" in assertIs<Status.Problem>(model.state.status).text)
    }

    @Test
    fun skipsWhatDoesNotFitOrCannotBeCopied() = runTest {
        val move = Move(3)
        val model = model(move)
        model.scan()!!.join()
        move.beforeFetch = { if (it == 2) throw UploadException("This kind of file can't be moved yet.") }
        model.moveAll()!!.join()
        assertEquals(listOf("new1", "new3"), model.copied)
        assertEquals(setOf("old2") to 0, model.state.skipped to model.state.left.size)
        assertTrue("1 item couldn't be copied" in assertIs<Status.Done>(model.state.status).text)

        val full = Move(2).apply { free = 1_000_000_010 }
        val other = model(full)
        other.scan()!!.join()
        other.moveAll()!!.join()
        assertEquals("Nothing copied", assertIs<Status.Done>(other.state.status).title)
        assertEquals(2, other.state.left.size)
    }

    private fun backup(email: String, vararg folders: String) = BackupSettings(email, folders.associateWith { it })

    @Test
    fun automaticBackupDoesEveryAccountAndSwitchesBack() = runTest {
        val library = FakeLibrary(listOf(backup("b@gmail.com", "Camera"), backup("a@gmail.com", "DCIM")))
        val model = model(FakePage(emptyMap()), library)
        model.backUp(automatic = true)
        advanceUntilIdle()
        assertEquals(listOf("b@gmail.com" to setOf("Camera"), "a@gmail.com" to setOf("DCIM")), library.looked)
        assertEquals("a@gmail.com", model.state.email)
        assertEquals(listOf<String?>("now", "now"), model.state.backups.map { it.lastRun })
        assertEquals(Status.Idle, model.state.status)
        assertNull(model(FakePage(emptyMap())).backUp())
    }

    @Test
    fun oneAccountsProblemDoesNotStopTheOthers() = runTest {
        val library = FakeLibrary(listOf(backup("gone@gmail.com", "Camera"), backup("b@gmail.com", "DCIM")))
        val model = model(FakePage(emptyMap()), library)
        model.backUp(automatic = true)
        advanceUntilIdle()
        assertEquals(listOf<String?>(null, "now"), library.backups.map { it.lastRun })
        assertTrue("gone@gmail.com" in assertIs<Status.Problem>(model.state.status).text)
        assertEquals("a@gmail.com", model.state.email)
    }

    @Test
    fun sameNamedFoldersShowWhereTheyAre() {
        assertEquals("DCIM", placeOf("/storage/emulated/0/DCIM/Facebook/a.jpg"))
        assertEquals("Phone storage", placeOf("/storage/emulated/0/Pictures/a.jpg"))
        assertEquals("SD card/DCIM", placeOf("/storage/1A2B-3C4D/DCIM/Camera/a.jpg"))
        val folders = listOf(BackupFolder("1", "Facebook", 20, "DCIM"), BackupFolder("2", "Facebook", 7, "Pictures"), BackupFolder("3", "Camera", 1, "DCIM"))
        assertEquals(listOf("Facebook (DCIM)", "Facebook (Pictures)", "Camera"), folders.tellApart().map { it.label })
    }

    @Test
    fun eachAccountKeepsItsOwnFolders() = runTest {
        val library = FakeLibrary(listOf(backup("b@gmail.com", "Camera")))
        val model = model(FakePage(emptyMap()), library)
        model.saveBackup(listOf(BackupFolder("DCIM", "DCIM", 1)))
        assertEquals(setOf("DCIM"), model.state.backup?.folders?.keys)
        model.backUp() // by hand: only the account on screen
        advanceUntilIdle()
        assertEquals(listOf("a@gmail.com" to setOf("DCIM")), library.looked)
        model.saveBackup(emptyList())
        assertEquals(listOf("b@gmail.com"), library.backups.map { it.email })
    }

    @Test
    fun tellsAboutNewerVersionsOnly() = runTest {
        fun release(tag: String, file: String) = HttpClient(MockEngine {
            respond("""{"tag_name":"$tag","assets":[{"browser_download_url":"$file"}]}""")
        })
        val app = "https://github.com/PizzaSpark/gphotos-freer/releases/download/v1.10.0/photos-freer-1.10.0.apk"
        assertEquals(Update("1.10.0", app), findUpdate(release("v1.10.0", app), "1.9.2"))
        assertNull(findUpdate(release("v1.10.0", app), "1.10.0"))
        assertNull(findUpdate(release("v1.10.0", app), "2.0"))
        assertNull(findUpdate(release("v1.10.0", "https://example.com/other.apk"), "1.9.2"))
        assertNull(findUpdate(release("v1.10.0", app.replace(".apk", ".zip")), "1.9.2"))
    }
}
