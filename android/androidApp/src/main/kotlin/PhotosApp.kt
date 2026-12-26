package com.seanti.gphotosfreer

import android.app.Application
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.MainScope
import java.security.MessageDigest

/** Holds the work, so it goes on when the screen is closed. */
class PhotosApp : Application() {
    var open = false // the app is on screen
    val library by lazy { MediaLibrary(this) }
    val model by lazy {
        val http = HttpClient(OkHttp) {
            install(HttpTimeout) { connectTimeoutMillis = 30_000; socketTimeoutMillis = 120_000 }
        }
        val page = HiddenPage(this)
        val helpers by lazy { assets.open("webapi.js").bufferedReader().use { it.readText() } }
        AppModel(
            MainScope(), http, SavedAccounts(this), PhoneWorkspace(this), library,
            site = { PhotosSite(page, it, helpers) },
            sha1 = { MessageDigest.getInstance("SHA-1").digest(it) },
            version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty(),
        )
    }
}
