package com.seanti.gphotosfreer

import android.Manifest
import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.common.AccountPicker
import kotlinx.coroutines.delay
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val app get() = application as PhotosApp
    private val model get() = app.model
    private var signingInAs by mutableStateOf<String?>(null)
    private var screen by mutableStateOf(Screen.Home)

    private val picker = registerForActivityResult(PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) inBackground { model.upload(uris.map(app.library::picked)) }
    }

    // The account list only tells the app the email; Google still asks for the sign-in once.
    private val accounts = registerForActivityResult(StartActivityForResult()) { result ->
        result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let(::startSignIn)
    }

    private var afterAsking: () -> Unit = {}
    private val asking = registerForActivityResult(RequestMultiplePermissions()) { afterAsking() }

    /** Asks for what's missing, then goes on either way. */
    private fun asked(permissions: List<String>, then: () -> Unit) {
        val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return then()
        afterAsking = then
        asking.launch(missing.toTypedArray())
    }

    private val notify = listOfNotNull(Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 })

    /** Starts long work that goes on when the app is closed. */
    private fun inBackground(tellResult: Boolean = false, work: () -> Unit) {
        work()
        WorkService.start(this, tellResult)
    }

    /** Folder backup needs to see the photos, and Android has to let it run while the app is closed. */
    private fun chooseFolders(once: Boolean) = asked(MediaLibrary.permissions() + notify) {
        if (app.library.canRead()) model.chooseFolders(once)
        else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun batteryLimited() = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    override fun onStart() { super.onStart(); app.open = true; WorkService.clearResult(this) }
    override fun onStop() { app.open = false; super.onStop() }

    override fun onResume() {
        super.onResume()
        model.batteryLimited(batteryLimited()) // the user may just have changed it
        model.lookForUpdate()
    }

    @SuppressLint("BatteryLife") // uploading while the app is closed is what this is for
    private fun openBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", packageName, null)))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    private fun openPage(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) model.opened()
        val actions = Actions(
            chooseAccount = ::chooseAccount,
            signIn = ::startSignIn,
            switchTo = { model.switchTo(it) },
            signOut = { model.signOut() },
            pick = {
                // With access, uploads keep their real names, dates and places.
                asked(MediaLibrary.permissions() + notify) {
                    if (app.library.canRead()) picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    else model.problem("Without access to all your photos, Android removes the place, date and name from what you upload. Allow it in the phone's Settings, under Apps, Photos Freer, Permissions.")
                }
            },
            refresh = { model.refresh() },
            checkFree = { model.checkFree() },
            scan = { model.scan() },
            move = { asked(notify) { inBackground(tellResult = true) { model.moveAll() } } },
            chooseFolders = { chooseFolders(once = false) },
            pickFolders = { chooseFolders(once = true) },
            uploadFolders = { inBackground { model.uploadFolders(it) } },
            setOptions = { model.setOptions(it) },
            closeFolders = { model.closeFolders() },
            cover = { app.library.cover(it) },
            saveBackup = { model.saveBackup(it) },
            openBattery = ::openBattery,
            backUp = { inBackground { model.backUp() } },
            trash = { inBackground { model.trashOld(it) } },
            stop = { model.stop() },
            dismiss = { model.dismiss() },
            preview = { key, large -> model.preview(key, large) },
            getUpdate = { openPage(it.url) },
        )
        setContent {
            AppTheme(wallpaperColors()) {
                val email = signingInAs
                val state = model.state
                if (email != null) {
                    SignInPage(email, onClose = { signingInAs = null }) { code ->
                        signingInAs = null
                        screen = Screen.Home
                        model.finishSignIn(email, code)
                    }
                } else {
                    BackHandler(screen != Screen.Home) { screen = if (screen == Screen.Review) Screen.Space else Screen.Home }
                    BackHandler(state.folders != null) { model.closeFolders() }
                    App(state, actions, screen, onScreen = { screen = it })
                }
            }
        }
    }

    /** Colors from the phone's wallpaper (Android 12 and up). */
    @Composable
    private fun wallpaperColors(): ColorScheme? = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> null
        isSystemInDarkTheme() -> dynamicDarkColorScheme(this)
        else -> dynamicLightColorScheme(this)
    }

    /** Google's account picker, or Android's plainer one on phones without Google Play Services. */
    private fun chooseAccount() {
        val google = listOf("com.google")
        try {
            accounts.launch(AccountPicker.newChooseAccountIntent(AccountPicker.AccountChooserOptions.Builder()
                .setAllowableAccountsTypes(google).setAlwaysShowAccountPicker(true).build()))
        } catch (_: ActivityNotFoundException) {
            accounts.launch(AccountManager.newChooseAccountIntent(null, null, google.toTypedArray(), null, null, null, null))
        }
    }

    private fun startSignIn(email: String) = CookieManager.getInstance().removeAllCookies { signingInAs = email }
}

/**
 * Fills the email box on Google's page once it's drawn and taps Next, so only the password is left.
 * Never overwrites typing, and taps Next only once, so going back to fix the email works.
 */
private fun fillEmail(email: String) = """
    (() => {
        let tries = 0;
        const timer = setInterval(() => {
            const box = document.querySelector('input[name=identifier], input[type=email]');
            if (++tries > 60 || (box && box.value)) return clearInterval(timer);
            if (!box || !box.offsetParent) return;
            box.focus();
            if (!document.execCommand('insertText', false, ${JSONObject.quote(email)})) {
                box.value = ${JSONObject.quote(email)};
                box.dispatchEvent(new Event('input', { bubbles: true }));
            }
            if (sessionStorage.getItem('emailSent')) return;
            sessionStorage.setItem('emailSent', '1');
            setTimeout(() => (document.querySelector('#identifierNext button') || document.querySelector('#identifierNext'))?.click(), 300);
        }, 250);
    })()
""".trimIndent()

/** Google's own sign-in page. The password goes straight to Google; the app only picks up the one-time code. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SignInPage(email: String, onClose: () -> Unit, onCode: (String) -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    // One Google page back first, then back to the app.
    val back = { web?.takeIf { it.canGoBack() }?.goBack() ?: onClose() }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ back() }) { Icon(painterResource(R.drawable.ic_back), "Back") }
            Text("Sign in with Google", style = MaterialTheme.typography.titleMedium)
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (Uri.parse(url).host == "accounts.google.com") view.evaluateJavascript(fillEmail(email), null)
                        }
                    }
                    loadUrl(SIGN_IN_URL)
                    web = this
                }
            },
            onRelease = WebView::destroy,
        )
    }
    LaunchedEffect(Unit) {
        while (true) {
            val code = CookieManager.getInstance().getCookie(SIGN_IN_URL).orEmpty().split("; ")
                .firstOrNull { it.startsWith("$CODE_COOKIE=") }?.substringAfter('=')
            if (!code.isNullOrEmpty()) {
                onCode(code)
                break
            }
            delay(500)
        }
    }
}
