package com.seanti.gphotosfreer

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** The Google Photos website in a browser page nobody sees. */
class HiddenPage(private val context: Context) : WebPage {
    private var loaded = CompletableDeferred<Unit>()
    private var view: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    private fun web() = view ?: WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString = DESKTOP // the phone version of the site suggests installing the app instead
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) { loaded.complete(Unit) }
        }
        view = this
    }

    override suspend fun open(url: String): Unit = withContext(Dispatchers.Main) {
        loaded = CompletableDeferred()
        web().loadUrl(url)
        withTimeoutOrNull(30_000) { loaded.await() }
    }

    override suspend fun url(): String = withContext(Dispatchers.Main) { web().url.orEmpty() }

    override suspend fun signOut(): Unit = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { done -> CookieManager.getInstance().removeAllCookies { done.resume(Unit) } }
    }

    override suspend fun eval(js: String): String = withContext(Dispatchers.Main) {
        // A page that is being replaced may never answer.
        withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine { done -> web().evaluateJavascript(js) { if (done.isActive) done.resume(it ?: "null") } }
        } ?: "null"
    }

    fun close() { view?.destroy(); view = null }

    companion object {
        const val DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"
    }
}
