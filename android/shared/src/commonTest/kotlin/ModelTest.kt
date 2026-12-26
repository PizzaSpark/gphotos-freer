package com.seanti.gphotosfreer

import androidx.compose.ui.graphics.ImageBitmap
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
    override fun emails() = listOf("a@gmail.com", "b@gmail.com")
    override fun load(email: String) = if (email !in emails()) null else "Email=$email&androidId=1&Token=t"
    override fun save(email: String, signIn: String) {}
    override fun remove(email: String) {}
    override fun picture(email: String): ImageBitmap? = null
    override fun savePicture(email: String, image: ByteArray) {}
    override fun storage(email: String): Storage? = null
    override fun saveStorage(email: String, storage: Storage) {}
}

private class NoWorkspace : Workspace {
    override suspend fun picture(url: String) = null
    override fun freeBytes() = 5_000_000_000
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
    private fun TestScope.model(page: WebPage, library: PhoneLibrary = FakeLibrary()) = AppModel(
        this, HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), FakeStore("a@gmail.com"), NoWorkspace(), library,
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
