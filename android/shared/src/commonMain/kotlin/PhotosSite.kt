package com.seanti.gphotosfreer

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** A hidden browser page. */
interface WebPage {
    suspend fun open(url: String)
    suspend fun url(): String

    suspend fun signOut()

    /** Runs JavaScript and returns its result as JSON ("null" if there is none). Doesn't wait for promises. */
    suspend fun eval(js: String): String
}

class SiteException(message: String) : Exception(message)

data class CloudItem(
    val mediaKey: String,
    val dedupKey: String,
    val name: String,
    val size: Long,
    val spaceTaken: Long,
    val takenMillis: Long,
    val owned: Boolean,
    val live: Boolean = false, // a photo with a video attached; only one half could be copied
) {
    val isVideo get() = VIDEO_ENDINGS.any { name.endsWith(it, ignoreCase = true) }

    private companion object { val VIDEO_ENDINGS = listOf(".mp4", ".mov", ".m4v", ".3gp", ".mkv", ".webm", ".avi") }
}

/** [takesUpSpace] is null while Google hasn't worked it out yet. */
data class ItemInfo(val name: String?, val size: Long, val takesUpSpace: Boolean?, val original: Boolean, val takenMillis: Long = 0)

data class Details(val dedupKey: String, val takenMillis: Long)

data class Album(val key: String, val title: String, val shared: Boolean)

/** The albums an item is in, and whether it's a favorite. */
data class Belongings(val albums: List<Album>, val favorite: Boolean, val dedupKey: String) {
    /** Without shared albums: adding a copy there would show up for the other people in it. */
    val ownAlbums get() = albums.filter { !it.shared }.mapTo(mutableSetOf()) { it.key }
}

data class Storage(val used: Long, val total: Long, val drive: Long, val gmail: Long, val photos: Long)

/** The photos.google.com website as one account. [helpers] is the PC tool's webapi.js. */
class PhotosSite(private val page: WebPage, private val account: GoogleAccount, private val helpers: String) {
    private val opening = Mutex()
    private val turns = Semaphore(TURNS)
    private val leaving = Mutex()
    private var ready = false
    private var calls = 0

    /** Everything that takes up space. */
    suspend fun scan(progress: (seen: Long, found: Long) -> Unit): List<CloudItem> = sharing {
        val answer = call("gpf.scan()") {
            val now = Json.parseToJsonElement(page.eval("window.__gpfProgress || null")) as? JsonObject
            if (now != null) progress(now.long("items"), now.long("found"))
        } as? JsonObject ?: throw changed()
        (answer["found"] as? JsonArray ?: throw changed()).map {
            it as JsonObject
            CloudItem(it.text("mediaKey") ?: throw changed(), it.text("dedupKey") ?: throw changed(), it.text("name") ?: "photo",
                it.long("size"), it.long("spaceTaken"), it.long("taken"), (it["owned"] as? JsonPrimitive)?.booleanOrNull != false,
                (it["live"] as? JsonPrimitive)?.booleanOrNull == true)
        }
    }

    suspend fun info(mediaKeys: List<String>): Map<String, ItemInfo> = sharing {
        val answer = call("gpf.spaceInfo(${JsonArray(mediaKeys.map(::JsonPrimitive))})") as? JsonObject ?: throw changed()
        answer.mapValues { (_, it) ->
            it as JsonObject
            ItemInfo(it.text("name"), it.long("size"), (it["takesUpSpace"] as? JsonPrimitive)?.booleanOrNull,
                (it["original"] as? JsonPrimitive)?.booleanOrNull == true, it.long("taken"))
        }
    }

    /** Items that couldn't be read are left out. */
    suspend fun belongings(mediaKeys: List<String>): Map<String, Belongings> = sharing {
        val answer = call("gpf.belongings(${JsonArray(mediaKeys.map(::JsonPrimitive))})") as? JsonObject ?: throw changed()
        answer.mapValues { (_, it) ->
            it as JsonObject
            Belongings((it["albums"] as? JsonArray ?: throw changed()).map { a ->
                a as JsonObject
                Album(a.text("key") ?: throw changed(), a.text("title").orEmpty(), (a["shared"] as? JsonPrimitive)?.booleanOrNull != false)
            }, (it["favorite"] as? JsonPrimitive)?.booleanOrNull == true, it.text("dedupKey") ?: throw changed())
        }
    }

    /** Items that are already in the album stay in it once. */
    suspend fun addToAlbum(album: String, mediaKeys: List<String>): Unit = sharing {
        call("gpf.addToAlbum(${JsonPrimitive(album)}, ${JsonArray(mediaKeys.map(::JsonPrimitive))})")
    }

    suspend fun favorite(dedupKeys: List<String>): Unit = sharing {
        call("gpf.favorite(${JsonArray(dedupKeys.map(::JsonPrimitive))})")
    }

    /** Moves items to Trash, where they can be restored for 60 days. */
    suspend fun trash(dedupKeys: List<String>): Unit = sharing {
        call("gpf.trash(${JsonArray(dedupKeys.map(::JsonPrimitive))})")
    }

    /** The key for trashing an item, and when it was taken. */
    suspend fun details(mediaKey: String): Details? = sharing {
        val item = call("gpf.rpc('VrseUb', [${JsonPrimitive(mediaKey)}, null, null, null, null]).then(i => ({ key: i?.[0]?.[3], taken: i?.[0]?.[2] }))") as? JsonObject
        item?.text("key")?.let { Details(it, item.long("taken")) }
    }

    /** Where to get smaller pictures of an item: add "=w400-h400" for the size. Only works with the page's sign-in. */
    suspend fun pictureOf(mediaKey: String): String? = sharing {
        (call("gpf.rpc('VrseUb', [${JsonPrimitive(mediaKey)}, null, null, null, null]).then(i => i?.[0]?.[1]?.[0])") as? JsonPrimitive)?.contentOrNull
    }

    /** Where to download the original file. */
    suspend fun originalUrl(mediaKey: String): String = sharing {
        val key = JsonPrimitive(mediaKey)
        (call("gpf.originalUrl($key).then(u => u || gpf.zipUrl([$key]).then(z => z?.url))") as? JsonPrimitive)?.contentOrNull
            ?: throw SiteException("Google didn't give a download link.")
    }

    /** How full the account is, from Google One's storage page. */
    suspend fun storage(): Storage = alone {
        connect()
        ready = false
        page.open("https://one.google.com/storage/management")
        repeat(40) {
            if (sameAccount(shownEmail())) {
                val answer = Json.parseToJsonElement(page.eval(STORAGE_JS)) as? JsonObject
                parseStorage(answer?.text("data"), answer?.text("text").orEmpty())?.let { return@alone it }
            }
            delay(500)
        }
        throw SiteException("Couldn't read how full your storage is.")
    }

    /** The address of the account's profile picture, or null if it has none. */
    suspend fun pictureUrl(): String? = sharing {
        connect()
        repeat(20) {
            val found = Json.parseToJsonElement(page.eval(PICTURE_JS)) as? JsonPrimitive
            found?.contentOrNull?.let { return@sharing it.substringBeforeLast('=') + "=s160-c" }
            delay(250)
        }
        null
    }

    private suspend fun <T> sharing(block: suspend () -> T): T = turns.withPermit { block() }

    /** For opening another page: waits until every question is answered, and holds up new ones. */
    private suspend fun <T> alone(block: suspend () -> T): T = leaving.withLock {
        var held = 0
        try {
            repeat(TURNS) { turns.acquire(); held++ }
            block()
        } finally {
            repeat(held) { turns.release() }
        }
    }

    private suspend fun call(expression: String, whileWaiting: suspend () -> Unit = {}): JsonElement {
        repeat(4) {
            connect()
            val slot = "window.__call${++calls}"
            page.eval("$slot = null; Promise.resolve().then(() => $expression).then(v => $slot = { value: v ?? null }, e => $slot = { error: String(e) }); 1")
            while (true) {
                delay(250)
                // Google Photos sometimes reloads its own page, which drops the helpers and the call.
                if (page.eval("typeof gpf === 'object' && $slot !== undefined") != "true") break
                val answer = Json.parseToJsonElement(page.eval(slot)) as? JsonObject
                if (answer == null) { whileWaiting(); continue }
                page.eval("delete $slot; 1")
                val error = answer.text("error")
                if (error != null && "gpf" in error) break // reloaded just before the call
                error?.let { throw SiteException("Google Photos didn't answer ($it).") }
                return answer["value"] ?: throw changed()
            }
        }
        throw SiteException("Google Photos kept reloading. Try again.")
    }

    /** Opens Google Photos as this account. The hidden page is only ever signed in to one account. */
    private suspend fun connect() = opening.withLock {
        if (ready && page.eval("typeof gpf === 'object'") == "true") return@withLock
        ready = false
        page.open(HOME)
        if (!sameAccount(waitForEmail())) {
            page.signOut()
            page.open(account.webSignIn(HOME))
            if (!sameAccount(waitForEmail())) throw SiteException("Couldn't open Google Photos as ${account.email}. Try again.")
        }
        page.eval("$helpers; 1")
        ready = true
    }

    private suspend fun waitForEmail(): String? {
        repeat(40) {
            shownEmail()?.let { return it }
            if ("/photos/about" in page.url()) return null // the page for people who aren't signed in
            delay(250)
        }
        return null
    }

    private suspend fun shownEmail() =
        (Json.parseToJsonElement(page.eval("window.WIZ_global_data?.SNlM0e && window.WIZ_global_data.oPEP7c || null")) as? JsonPrimitive)?.contentOrNull

    private fun sameAccount(shown: String?) = shown != null && accountKey(shown) == accountKey(account.email)

    private fun changed() = SiteException("Google Photos changed something, so the app needs an update.")

    private companion object {
        const val TURNS = 32
        const val HOME = "https://photos.google.com/"
        const val PICTURE_JS = """[...document.querySelectorAll('img')].map(i => i.src)
            .find(s => /^https:\/\/lh3\.googleusercontent\.com\/(ogw|a)\//.test(s)) ?? null"""
        const val STORAGE_JS = """(() => {
            const t = [...document.querySelectorAll('script')].map(s => s.textContent)
                .find(t => t.startsWith('AF_initDataCallback') && t.includes('storage/management/'));
            return { data: t ? t.slice(t.indexOf('data:') + 5, t.lastIndexOf(', sideChannel')) : null, text: document.body?.innerText ?? '' };
        })()"""
    }
}

/** Gmail ignores dots and capitals, so two spellings can be the same account. */
fun accountKey(email: String): String {
    val (name, domain) = email.trim().lowercase().let { it.substringBefore('@') to it.substringAfter('@') }
    return if (domain == "gmail.com" || domain == "googlemail.com") name.replace(".", "") + "@gmail.com" else "$name@$domain"
}

private val USED_OF_TOTAL = Regex("""(\d[\d.,]*)\s?([KMGT]?B)\s+\D{1,12}\s+(\d[\d.,]*)\s?([KMGT]?B)""") // "8.89 GB of 400 GB"

/** Reads Google One's storage page: exact bytes per product from its data, the totals from its text. */
fun parseStorage(data: String?, text: String): Storage? {
    val (used, usedUnit, total, totalUnit) = USED_OF_TOTAL.find(text)?.destructured ?: return null
    val parts = mutableMapOf<String, Long>()
    ((data?.let(Json::parseToJsonElement) as? JsonArray)?.firstOrNull() as? JsonArray)?.forEach { entry ->
        val product = Regex(""""storage/management/(\w+)"""").find(entry.toString())?.groupValues?.get(1) ?: return@forEach
        (entry as? JsonArray)?.firstNotNullOfOrNull { v -> ((v as? JsonArray)?.takeIf { it.size == 2 }?.get(1) as? JsonPrimitive)?.longOrNull }
            ?.let { parts[product] = it }
    }
    fun bytes(number: String, unit: String) =
        (number.replace(',', '.').toDouble() * (0 until listOf("B", "KB", "MB", "GB", "TB").indexOf(unit)).fold(1L) { n, _ -> n * 1024 }).toLong()
    return Storage(bytes(used, usedUnit), bytes(total, totalUnit), parts["drive"] ?: 0, parts["gmail"] ?: 0, parts["photos"] ?: 0)
}

fun sizeText(bytes: Long): String {
    var n = bytes.toDouble()
    for (unit in listOf("B", "KB", "MB", "GB")) {
        if (n < 1024) {
            if (unit == "B") return "$bytes B"
            val hundredths = kotlin.math.round(n * 100).toLong()
            return "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')} $unit"
        }
        n /= 1024
    }
    return "${kotlin.math.round(n * 100) / 100} TB"
}

private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() } ?: 0L
