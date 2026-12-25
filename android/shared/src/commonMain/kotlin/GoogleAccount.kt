package com.seanti.gphotosfreer

import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Parameters
import io.ktor.http.encodeURLParameter
import io.ktor.http.formUrlEncode
import io.ktor.http.parametersOf
import io.ktor.http.parseQueryString
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random
import kotlin.time.Clock

/** Google's page for adding an account to an Android device. It leaves a one-time code in the [CODE_COOKIE] cookie. */
const val SIGN_IN_URL = "https://accounts.google.com/EmbeddedSetup"
const val CODE_COOKIE = "oauth_token"

private const val AUTH_URL = "https://android.googleapis.com/auth"
private const val PHOTOS_APP = "com.google.android.apps.photos"
private const val PHOTOS_SIGNATURE = "24bb24c05e47e0aefa68a58a766179d9b613a600" // public fingerprint of Google's app

/** The email inside a saved sign-in. */
fun savedEmail(saved: String): String = parseQueryString(saved)["Email"].orEmpty()

class SignInException(message: String) : Exception(message)

/**
 * A signed-in Google account. [saved] is the same text the PC tool keeps in gp_auth.txt.
 * It works like a password: never log or show it.
 */
class GoogleAccount(private val http: HttpClient, val saved: String) {
    private val fields = parseQueryString(saved)
    val email: String = fields["Email"] ?: throw SignInException("The saved sign-in is damaged. Sign in again.")

    private val lock = Mutex()
    private var bearer = ""
    private var expires = 0L

    /** Short-lived token for Google Photos requests, renewed when it runs out. */
    suspend fun bearer(): String = lock.withLock {
        if (expires <= Clock.System.now().epochSeconds + 60) {
            val answer = authRequest(http, fields["androidId"].orEmpty(), Parameters.build {
                fields.forEach { name, values -> if (name !in NOT_SENT) appendAll(name, values) }
            })
            bearer = answer["Auth"] ?: throw SignInException("Google didn't accept the sign-in (${answer["Error"] ?: "no reason given"}).")
            expires = answer["Expiry"]?.toLongOrNull() ?: 0L
        }
        bearer
    }

    /** A one-time address that opens [page] already signed in to this account. Treat it like a password. */
    suspend fun webSignIn(page: String): String {
        val answer = authRequest(http, fields["androidId"].orEmpty(), Parameters.build {
            fields.forEach { name, values -> if (name !in NOT_SENT && name != "service") appendAll(name, values) }
            append("service", "weblogin:continue=${page.encodeURLParameter()}")
        })
        return answer["Auth"]?.takeIf { it.startsWith("https://accounts.google.com/") }
            ?: throw SignInException("Google didn't open its website for this account (${answer["Error"] ?: "no reason given"}). Sign in again.")
    }

    companion object {
        // With these included, Google can answer with an encrypted token.
        private val NOT_SENT = setOf("source", "operatorCountry")

        private val device = parametersOf(
            "device_country" to listOf("us"), "operatorCountry" to listOf("us"), "lang" to listOf("en_US"),
            "sdk_version" to listOf("36"), "google_play_services_version" to listOf("250932000"), "source" to listOf("android"),
        )

        /** Swaps the one-time [code] from the sign-in page for a lasting sign-in. */
        suspend fun signIn(http: HttpClient, email: String, code: String): GoogleAccount {
            val androidId = Random.nextBytes(8).toHexString()
            val answer = authRequest(http, androidId, Parameters.build {
                appendAll(device)
                append("accountType", "HOSTED_OR_GOOGLE")
                append("Email", email)
                append("has_permission", "1")
                append("add_account", "1")
                append("ACCESS_TOKEN", "1")
                append("Token", code)
                append("service", "ac2dm")
                append("androidId", androidId)
                append("client_sig", PHOTOS_SIGNATURE)
                append("callerSig", PHOTOS_SIGNATURE)
                append("droidguard_results", "dummy123")
            })
            val token = answer["Token"] ?: throw SignInException("Google didn't accept the sign-in (${answer["Error"] ?: "no reason given"}).")
            val account = GoogleAccount(http, Parameters.build {
                append("androidId", androidId)
                append("app", PHOTOS_APP)
                append("client_sig", PHOTOS_SIGNATURE)
                append("callerPkg", PHOTOS_APP)
                append("callerSig", PHOTOS_SIGNATURE)
                append("Email", answer["Email"] ?: email)
                appendAll(device)
                append("oauth2_foreground", "1")
                append("service", "oauth2:openid https://www.googleapis.com/auth/mobileapps.native https://www.googleapis.com/auth/photos.native")
                append("Token", token)
            }.formUrlEncode())
            account.bearer() // does Google Photos accept it?
            return account
        }

        private suspend fun authRequest(http: HttpClient, androidId: String, form: Parameters): Map<String, String> =
            http.submitForm(AUTH_URL, form) {
                header("app", PHOTOS_APP)
                header("device", androidId)
                header("User-Agent", "GoogleAuth/1.4 (Pixel XL PQ2A.190205.001); gzip")
            }.bodyAsText().lineSequence().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    }
}
