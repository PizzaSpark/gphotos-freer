package com.seanti.gphotosfreer

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = Color(0xFFB3260C), onPrimary = Color.White, primaryContainer = Color(0xFFFFDAD1), onPrimaryContainer = Color(0xFF3D0600),
    secondaryContainer = Color(0xFFFFE08D), onSecondaryContainer = Color(0xFF251A00), tertiary = Color(0xFFFFB01F), tertiaryContainer = Color(0xFFFFE9C2), onTertiaryContainer = Color(0xFF3A2800),
    background = Color(0xFFFFF8F6), onBackground = Color(0xFF261814), surface = Color(0xFFFFF8F6), onSurface = Color(0xFF261814),
    onSurfaceVariant = Color(0xFF5B403A), surfaceContainerHighest = Color(0xFFF8DDD7),
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB4A3), onPrimary = Color(0xFF621100), primaryContainer = Color(0xFF8B1D06), onPrimaryContainer = Color(0xFFFFDAD1),
    secondaryContainer = Color(0xFF594400), onSecondaryContainer = Color(0xFFFFE08D), tertiary = Color(0xFFFFBA45), tertiaryContainer = Color(0xFF5A4100), onTertiaryContainer = Color(0xFFFFDEA6),
    background = Color(0xFF1D100D), onBackground = Color(0xFFF8DDD7), surface = Color(0xFF1D100D), onSurface = Color(0xFFF8DDD7),
    onSurfaceVariant = Color(0xFFE4BEB5), surfaceContainerHighest = Color(0xFF41302C),
)

/** [colors] are the phone's own wallpaper colors where it has them. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppTheme(colors: ColorScheme? = null, dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = colors ?: if (dark) DarkColors else LightColors,
        motionScheme = MotionScheme.expressive(),
    ) { Surface(Modifier.fillMaxSize(), content = content) }
}

/** What the buttons do. */
class Actions(
    val chooseAccount: () -> Unit = {},
    val signIn: (String) -> Unit = {},
    val switchTo: (String) -> Unit = {},
    val signOut: () -> Unit = {},
    val pick: () -> Unit = {},
    val refresh: () -> Unit = {},
    val checkFree: () -> Unit = {},
    val scan: () -> Unit = {},
    val move: () -> Unit = {},
    val setOptions: (Options) -> Unit = {},
    val trash: (List<Moved>) -> Unit = {},
    val chooseFolders: () -> Unit = {},
    val pickFolders: () -> Unit = {},
    val uploadFolders: (List<BackupFolder>) -> Unit = {},
    val closeFolders: () -> Unit = {},
    val cover: suspend (String) -> ImageBitmap? = { null },
    val saveBackup: (List<BackupFolder>) -> Unit = {},
    val backUp: () -> Unit = {},
    val openBattery: () -> Unit = {},
    val getUpdate: (Update) -> Unit = {},
    val stop: () -> Unit = {},
    val dismiss: () -> Unit = {},
    val preview: suspend (mediaKey: String, large: Boolean) -> ImageBitmap? = { _, _ -> null },
)

enum class Screen { Home, AddAccount, Space, Review, Settings }

/** Everything but Google's own sign-in page. Folders being chosen or files moving take over the screen. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun App(state: HomeState, actions: Actions, screen: Screen = Screen.Home, detailsOpen: Boolean = false, onScreen: (Screen) -> Unit = {}) = CompositionLocalProvider(LocalDetailsOpen provides detailsOpen) {
    // Only the user's own pull shows the spinner; refreshing by itself stays quiet.
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(state.refreshing) { if (!state.refreshing) pulled = false }
    val pull = rememberPullToRefreshState()
    val spinning = pulled && state.refreshing
    val transfer = (state.status as? Status.Working)?.transfer
    val home = state.email != null && screen == Screen.Home && state.folders == null && transfer == null
    Box(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding()
            .pullToRefresh(spinning, pull, enabled = home && !state.busy) { pulled = true; actions.refresh() },
        Alignment.TopCenter,
    ) {
        when {
            transfer != null -> TransferScreen((state.status as Status.Working).text, transfer, actions.stop)
            state.email == null || screen == Screen.AddAccount -> SignIn(state, actions, onBack = { onScreen(Screen.Home) }.takeIf { state.email != null })
            state.folders != null -> FolderPicker(state, state.folders, actions)
            screen == Screen.Space -> SpaceScreen(state, actions, onScreen)
            screen == Screen.Review -> ReviewScreen(state, actions, onScreen)
            screen == Screen.Settings -> SettingsScreen(state, actions, onScreen)
            else -> Column(
                Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { Home(state, state.email, actions, onScreen) }
        }
        if (home) PullToRefreshDefaults.LoadingIndicator(pull, spinning, Modifier.align(Alignment.TopCenter))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SignIn(state: HomeState, actions: Actions, onBack: (() -> Unit)?) = BoxWithConstraints(Modifier.widthIn(max = 560.dp)) {
    Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(24.dp), Arrangement.SpaceBetween) {
        Box(Modifier.heightIn(min = 48.dp)) { onBack?.let { BackButton(it) } }
        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Hero(state.status, Modifier.padding(bottom = 24.dp))
            Text(if (onBack == null) "Back up your photos for free" else "Add another account", style = MaterialTheme.typography.displaySmallEmphasized, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text("Original quality, in Google Photos, using none of your storage.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.update?.let { UpdateCard(it, actions.getUpdate) }
            StatusCard(state.status, actions)
            SignedOut(state.busy, actions.chooseAccount, actions.signIn)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SignedOut(busy: Boolean, onChooseAccount: () -> Unit, onSignIn: (String) -> Unit) {
    var typing by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf("") }
    val ready = !busy && '@' in typed
    if (typing) {
        TextField(
            typed, { typed = it }, Modifier.fillMaxWidth(),
            label = { Text("Google account email") }, singleLine = true, shape = RoundedCornerShape(20.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (ready) onSignIn(typed.trim()) }),
            colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        )
        BigButton("Sign in", ready) { onSignIn(typed.trim()) }
    } else {
        BigButton("Choose Google account", !busy, onChooseAccount)
        TextButton({ typing = true }, ButtonDefaults.shapes(), Modifier.fillMaxWidth(), enabled = !busy) { Text("Type an email instead") }
    }
    Text(
        "You sign in once on Google's page, then tap I agree. If Google asks who the account is for, pick yourself.", Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
    )
}

/** Expressive button: its corners tighten while it's pressed. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BigButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val height = ButtonDefaults.MediumContainerHeight
    Button(onClick, ButtonDefaults.shapesFor(height), Modifier.fillMaxWidth().heightIn(min = height), enabled = enabled) {
        Text(text, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}

/** The icon's picture in the phone's colors; while working it becomes Material's shape-shifting loader. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Hero(status: Status, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.size(200.dp), Alignment.Center) {
        if (status is Status.Working) {
            LoadingIndicator(Modifier.size(200.dp), color = colors.primary)
        } else {
            val shape = (if (status is Status.Done) MaterialShapes.Sunny else MaterialShapes.Cookie9Sided).toShape()
            Box(Modifier.size(200.dp).clip(shape).background(colors.primaryContainer).drawBehind {
                fun at(x: Float, y: Float) = Offset(size.width * x, size.height * y)
                val hill = Path().apply {
                    moveTo(0f, size.height * .78f)
                    cubicTo(at(.2f, .58f).x, at(.2f, .58f).y, at(.38f, .64f).x, at(.38f, .64f).y, at(.5f, .72f).x, at(.5f, .72f).y)
                    cubicTo(at(.66f, .82f).x, at(.66f, .82f).y, at(.8f, .62f).x, at(.8f, .62f).y, size.width, size.height * .68f)
                    lineTo(size.width, size.height); lineTo(0f, size.height); close()
                }
                drawPath(hill, colors.primary.copy(alpha = .28f))
                drawCircle(colors.tertiary, size.width * .07f, at(.75f, .32f))
                val head = Path().apply {
                    moveTo(at(.5f, .34f).x, at(.5f, .34f).y)
                    lineTo(at(.67f, .53f).x, at(.67f, .53f).y); lineTo(at(.33f, .53f).x, at(.33f, .53f).y); close()
                }
                drawPath(head, colors.onPrimaryContainer)
                drawPath(head, colors.onPrimaryContainer, style = Stroke(size.width * .08f, join = StrokeJoin.Round))
                drawLine(colors.onPrimaryContainer, at(.5f, .5f), at(.5f, .7f), size.width * .17f, StrokeCap.Round)
            })
        }
    }
}
