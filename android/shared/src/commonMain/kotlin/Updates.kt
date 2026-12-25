package com.seanti.gphotosfreer

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val REPO = "PizzaSpark/gphotos-freer"

/** A newer version of this app, and the address of its file. */
data class Update(val version: String, val url: String)

/** Asks GitHub for the newest release. Null when [current] is the newest, or the release has no app in it. */
suspend fun findUpdate(http: HttpClient, current: String): Update? {
    val answer = http.get("https://api.github.com/repos/$REPO/releases/latest")
    if (!answer.status.isSuccess()) throw SiteException("GitHub didn't answer.")
    val release = Json.parseToJsonElement(answer.bodyAsText()).jsonObject
    val version = release.getValue("tag_name").jsonPrimitive.content.removePrefix("v")
    val url = release.getValue("assets").jsonArray.map { it.jsonObject.getValue("browser_download_url").jsonPrimitive.content }
        .find { it.startsWith("https://github.com/$REPO/") && it.endsWith(".apk") }
    return if (url != null && isNewer(version, current)) Update(version, url) else null
}

/** 1.10.0 is newer than 1.9.2. */
fun isNewer(version: String, than: String): Boolean {
    val (a, b) = listOf(version, than).map { text -> text.split('.').map { it.toIntOrNull() ?: 0 } }
    for (i in 0 until maxOf(a.size, b.size)) {
        val (x, y) = (a.getOrNull(i) ?: 0) to (b.getOrNull(i) ?: 0)
        if (x != y) return x > y
    }
    return false
}
