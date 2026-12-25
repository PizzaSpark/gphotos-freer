package com.seanti.gphotosfreer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Simple line drawings. Each is made of lines through points, given as parts of the size. */
internal enum class Glyph(vararg val lines: List<Pair<Float, Float>>) {
    Back(listOf(.8f to .5f, .2f to .5f), listOf(.48f to .22f, .2f to .5f, .48f to .78f)),
    Plus(listOf(.5f to .16f, .5f to .84f), listOf(.16f to .5f, .84f to .5f)),
    Check(listOf(.18f to .52f, .42f to .75f, .84f to .28f)),
    Upload(listOf(.5f to .68f, .5f to .14f), listOf(.26f to .38f, .5f to .14f, .74f to .38f), listOf(.16f to .66f, .16f to .86f, .84f to .86f, .84f to .66f)),
    Swap(listOf(.14f to .34f, .84f to .34f), listOf(.64f to .14f, .84f to .34f, .64f to .54f), listOf(.86f to .7f, .16f to .7f), listOf(.34f to .52f, .16f to .7f, .34f to .88f)),
    Down(listOf(.22f to .38f, .5f to .66f, .78f to .38f)),
    Up(listOf(.22f to .64f, .5f to .36f, .78f to .64f)),
    Alert(listOf(.5f to .16f, .5f to .58f), listOf(.5f to .82f, .5f to .83f)),
}

@Composable
internal fun Draw(glyph: Glyph, color: Color, size: Dp = 24.dp) = Canvas(Modifier.size(size)) {
    glyph.lines.forEach { line ->
        line.zipWithNext { (x1, y1), (x2, y2) ->
            drawLine(color, Offset(this.size.width * x1, this.size.height * y1), Offset(this.size.width * x2, this.size.height * y2), this.size.width * .1f, StrokeCap.Round)
        }
    }
}

/** A drawing on Material's cookie shape. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Badge(glyph: Glyph, color: Color, on: Color, size: Dp = 48.dp) =
    Box(Modifier.size(size).clip(MaterialShapes.Cookie9Sided.toShape()).background(color), Alignment.Center) { Draw(glyph, on, size / 2) }

@Composable
internal fun Panel(color: Color = MaterialTheme.colorScheme.surfaceContainerHighest, content: @Composable ColumnScope.() -> Unit) =
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(28.dp), color) {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp), content = content)
    }

/** The top of every screen but the first. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BackButton(onBack: () -> Unit) = IconButton(onBack, Modifier.offset(x = (-12).dp).semantics { contentDescription = "Back" }) { Draw(Glyph.Back, MaterialTheme.colorScheme.onSurface) }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Heading(title: String, text: String) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, style = MaterialTheme.typography.headlineLargeEmphasized, fontWeight = FontWeight.Bold)
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Stays at the bottom, where a thumb reaches. */
@Composable
internal fun BottomBar(content: @Composable ColumnScope.() -> Unit) =
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp), content = content)
    }

/** The newest picture in a folder. */
@Composable
internal fun Cover(folder: String, load: suspend (String) -> ImageBitmap?, modifier: Modifier) {
    val cover by produceState<ImageBitmap?>(null, folder) { value = load(folder) }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        cover?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

internal fun itemCount(n: Int) = if (n == 1) "1 item" else "$n items"
