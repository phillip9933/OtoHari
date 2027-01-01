package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.otohari.core.printedPaper
import kotlin.math.hypot

/**
 * DroppedNeedle's printed-sleeve details on top of any palette. Phones only, and off by default.
 * Colors stay with the chosen theme. This adds the web app's typefaces, halftone corner,
 * paper track list and tilted sleeve.
 */
internal val LocalNeedleStyle = staticCompositionLocalOf { false }

internal val anton = FontFamily(Font(R.font.anton))
internal val plexMono = FontFamily(Font(R.font.plex_mono), Font(R.font.plex_mono_semibold, FontWeight.SemiBold))

/** Anton has one weight and is only for headings. Screen readers get the original capitals. */
@Composable
internal fun DisplayTitle(title: String, size: TextUnit, modifier: Modifier = Modifier, color: Color = headingInk,
                          maxLines: Int = Int.MAX_VALUE) {
    val locale = LocalConfiguration.current.locales[0]
    Text(title.uppercase(locale), modifier.clearAndSetSemantics { text = AnnotatedString(title); heading() },
        color = color, fontFamily = anton, fontWeight = FontWeight.Normal, fontSize = size, lineHeight = 1.12.em,
        maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun MonoLabel(label: String, modifier: Modifier = Modifier, color: Color = muted) {
    val locale = LocalConfiguration.current.locales[0]
    Text(label.uppercase(locale), modifier.clearAndSetSemantics { text = AnnotatedString(label) }, color = color,
        fontFamily = plexMono, fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = .06.em)
}

/** Halftone from the top right corner. Drawn once per size, under the page and clear of titles. */
internal fun Modifier.halftone(color: Color, strength: Float) = drawWithCache {
    val width = minOf(size.width * .4f, 170.dp.toPx())
    val height = minOf(size.height * .4f, 255.dp.toPx())
    if (width < 1f || height < 1f) return@drawWithCache onDrawBehind {}
    val dots = ImageBitmap(width.toInt() + 1, height.toInt() + 1)
    val pitch = 5.dp.toPx()
    CanvasDrawScope().draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(dots), Size(width, height)) {
        var line = 0
        var y = 0f
        while (y < height) {
            var x = if (line % 2 == 0) 0f else pitch / 2
            while (x < width) {
                val away = hypot(x / width, y / height)
                if (away < 1f) drawCircle(color, pitch * .36f * (1f - away * .8f), Offset(width - x, y),
                    alpha = strength * (1f - away) * (1f - away * .35f))
                x += pitch
            }
            y += pitch / 2
            line++
        }
    }
    onDrawBehind { drawImage(dots, Offset(size.width - width, 0f)) }
}

/** A printed sleeve has square art. */
internal val LocalSleeveArt = staticCompositionLocalOf { false }

@Composable
internal fun PaperRow(first: Boolean, last: Boolean, content: @Composable () -> Unit) {
    val page = LocalRolePalette.current
    if (!LocalNeedleStyle.current || page == null) return content()
    val paper = remember(page) { rgb(page.printedPaper) }
    val radius = 12.dp
    val shape = RoundedCornerShape(if (first) radius else 0.dp, if (first) radius else 0.dp,
        if (last) radius else 0.dp, if (last) radius else 0.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(paper).padding(start = 8.dp)) {
        content()
        if (!last) Spacer(Modifier.fillMaxWidth().height(1.dp).background(rgb(page.line).copy(alpha = .45f)))
    }
}

/** The cover on a paper sleeve with the record half out. The art is never cropped or covered. */
@Composable
internal fun VinylSleeve(modifier: Modifier = Modifier, cover: @Composable () -> Unit) {
    val label = actionFill
    BoxWithConstraints(modifier.aspectRatio(1.32f), contentAlignment = Alignment.CenterStart) {
        val sleeve = maxHeight * .97f
        Canvas(Modifier.size(sleeve * .92f).align(Alignment.CenterEnd)) {
            val r = size.minDimension / 2
            drawCircle(Color(0xff0b0e0c), r)
            var groove = r * .4f
            while (groove < r * .97f) {
                drawCircle(Color.White.copy(alpha = .05f), groove, style = Stroke(1.dp.toPx() / 2))
                groove += 3.dp.toPx()
            }
            val sheen = Color.White.copy(alpha = .17f)
            drawCircle(Brush.sweepGradient(0f to Color.Transparent, .10f to sheen, .19f to Color.Transparent,
                .55f to Color.Transparent, .62f to sheen, .70f to Color.Transparent, 1f to Color.Transparent), r)
            drawCircle(Color.White.copy(alpha = .2f), r - 1.dp.toPx(), style = Stroke(1.dp.toPx()))
            drawCircle(label, r * .32f)
            drawCircle(Color.Black.copy(alpha = .35f), r * .285f, style = Stroke(1.dp.toPx()))
            drawCircle(Color(0xff0b0e0c), r * .03f)
        }
        val corners = RoundedCornerShape(4.dp)
        Box(Modifier.size(sleeve).padding(3.dp).rotate(-1.5f).shadow(10.dp, corners).background(Color(0xfff6f3e8), corners)
            .border(1.dp, Color.Black.copy(alpha = .14f), corners).padding(7.dp)) {
            CompositionLocalProvider(LocalSleeveArt provides true, content = cover)
        }
    }
}
