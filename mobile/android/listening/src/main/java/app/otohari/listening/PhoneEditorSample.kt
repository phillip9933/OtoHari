package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import app.otohari.core.GridHistory
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.PlayerField
import app.otohari.core.PlayerTile

internal fun Modifier.editorGuides(color: Color) = drawBehind {
    val guide = color.copy(alpha = .12f)
    for (i in 0..30) {
        val x = i * size.width / 30f
        drawLine(guide, Offset(x, 0f), Offset(x, size.height))
    }
    for (i in 0..40) {
        val y = i * size.height / 40f
        drawLine(guide, Offset(0f, y), Offset(size.width, y))
    }
}

@Composable
internal fun Modifier.phoneCoverFade(): Modifier {
    val background = ink
    return drawWithCache {
        val gradient = Brush.verticalGradient(listOf(background.copy(alpha = 0f), background),
            startY = size.height * .7f, endY = size.height)
        onDrawWithContent { drawContent(); drawRect(gradient) }
    }
}

// A local illustration keeps the editor representative even without a library or network.
@Composable
internal fun SampleSunset(modifier: Modifier = Modifier.aspectRatio(1f)) {
    Canvas(modifier.clip(RoundedCornerShape(14.dp))) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(Color(0xffdc9992), Color(0xff906077))))
        drawCircle(Color(0xffffcc91), size.minDimension * .09f, Offset(w * .81f, h * .32f))
        for (i in 0..18) {
            val t = i / 18f
            val ridge = Path().apply {
                moveTo(0f, h * (.56f + t * .39f))
                cubicTo(w * .5f, h * (.73f - t * .08f), w * .57f, h * (.13f + t * .5f), w, h * (.4f + t * .48f))
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            val shade = if (t < .65f) lerp(Color(0xffe59b87), Color(0xff1c4153), t / .65f)
                else lerp(Color(0xff1c4153), Color(0xff131937), (t - .65f) / .35f)
            drawPath(ridge, shade)
            drawPath(ridge, Color.Black.copy(alpha = .12f), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
        }
    }
}

@Composable
internal fun PhoneTileSample(tile: PlayerTile, deck: DeckKey?, preview: Boolean) {
    val field = tile.field
    if (field.children.isNotEmpty()) {
        // Keep the selection and drag target on the whole group.
        val parts = tile.displayTiles()
        if (field == PlayerField.TrackInfo) Column(Modifier.fillMaxSize()) {
            for (part in parts) Box(Modifier.weight(part.h.toFloat())) { PhoneTileSample(part, null, preview) }
        } else Row(Modifier.fillMaxSize()) {
            for (part in parts) Box(Modifier.weight(part.w.toFloat()).fillMaxHeight(), contentAlignment = Alignment.Center) {
                PhoneTileSample(part, deck?.copy(tile = part), preview)
            }
        }
        return
    }
    if (field == PlayerField.QueuePanel) {
        QueuePanelSample()
        return
    }
    if (field.metadata) {
        val text = when (field) {
            PlayerField.Elapsed -> "1:24"
            PlayerField.Duration -> "3:42"
            PlayerField.Remaining -> "−2:18"
            else -> if (preview) tile.caption("Midnight Lines", "Mira", "Night Signals", 0, 12, 84000, 222000)
                else tile.caption("Track Title", "Artist Name", "Album Title", 0, 12, 84000, 222000)
        }
        DeckCaption(tile, text, television = false)
        return
    }
    if (deck == null && tile.hasPhoneFace) {
        if (field == PlayerField.Rating) PhoneGridStars(tile, 3) else PhoneGridFace(tile)
        return
    }
    val transport = when (field) {
        PlayerField.Previous -> Transport.Previous
        PlayerField.Next -> Transport.Next
        PlayerField.Play -> Transport.Play
        PlayerField.Toggle, PlayerField.Pause -> Transport.Pause
        else -> null
    }
    if (deck != null && transport != null) {
        val split = field == PlayerField.Play || field == PlayerField.Pause
        DeckFaceplate(deck) { tint ->
            DeckTransportGlyph(deck, transport, tint, tile.iconSize ?: 28.takeIf { split },
                field == PlayerField.Toggle, tile.playIcon)
        }
        return
    }
    val glyph = tile.phoneGlyph()
    val content: @Composable (Color) -> Unit = { tint ->
        val large = field in listOf(PlayerField.Toggle, PlayerField.Play, PlayerField.Pause)
        val icon = if (tile.appearance.iconMode == "fill") Modifier.fillMaxSize(.58f)
            else Modifier.size((tile.iconSize ?: if (large) 32 else 20).dp)
        when {
            field == PlayerField.Rating -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                repeat(5) { index ->
                    Icon(painterResource(if (index < 3) R.drawable.oh_star_filled else R.drawable.oh_star),
                        null, Modifier.weight(1f).sizeIn(maxHeight = 20.dp), tint = if (deck == null) lime else tint)
                }
            }
            glyph != null -> Icon(painterResource(glyph), null, icon, tint)
            field == PlayerField.Output -> TransportGlyph(Transport.Cast, tint, icon.aspectRatio(1f), false)
            else -> Text(when (field) {
                PlayerField.UpNext -> tile.displayTitle + if (tile.preview) "\n02   Daylight\n03   After Hours" else ""
                PlayerField.Quality -> "FLAC · 44.1 kHz"
                else -> field.title
            }, color = tint, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 8, overflow = TextOverflow.Ellipsis)
        }
    }
    if (deck != null) DeckFaceplate(deck, content = content) else content(lettering)
}

@Composable
internal fun PhoneEditorTools(add: () -> Unit, edit: () -> Unit,
                              library: (() -> Unit)? = null, preview: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(12.dp)
    @Composable
    fun RowScope.action(title: String, glyph: Int, click: () -> Unit, highlighted: Boolean = false) {
        val accent = if (highlighted) lime else lettering
        SecondaryButton(click, Modifier.weight(1f).heightIn(min = 48.dp), shape = shape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            colors = ButtonDefaults.buttonColors(if (highlighted) lime.copy(alpha = .12f) else phoneRaised, accent)) {
            Icon(painterResource(glyph), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(title, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        action("Add item", R.drawable.oh_plus, add)
        action("Edit item", R.drawable.oh_pencil, edit, highlighted = true)
    }
    if (library != null && preview != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        action("Layout library", R.drawable.oh_layout_grid, library)
        action("Preview", R.drawable.oh_eye, preview)
    }
}

@Composable
internal fun PhoneEditorHeader(history: GridHistory, recovered: Boolean, replace: (GridHistory) -> Unit,
                              preview: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Now Playing layout", color = lime, fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            if (recovered && !history.canUndo) Text("Recovered draft", color = muted, fontSize = 12.sp)
        }
        if (history.canUndo) TextButton({ replace(history.undo()) }, contentPadding = PaddingValues(4.dp)) { Text("Undo") }
        if (history.canRedo) TextButton({ replace(history.redo()) }, contentPadding = PaddingValues(4.dp)) { Text("Redo") }
        IconButton(preview) { Icon(painterResource(R.drawable.oh_eye), "Preview", tint = lettering) }
    }
}

@Composable
internal fun PhoneEditorFooter(add: () -> Unit, edit: () -> Unit,
                              cancel: () -> Unit, library: () -> Unit, apply: () -> Unit) {
    PhoneEditorTools(add, edit)
    Text("Pinch to zoom · Hold to move · Drag the corner to resize", color = muted, fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    val padding = PaddingValues(horizontal = 6.dp)
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(cancel, contentPadding = padding, shape = shape,
            colors = ButtonDefaults.textButtonColors(containerColor = warning.copy(alpha = .10f), contentColor = warning)) { Text("Exit") }
        SecondaryButton(library, Modifier.weight(1f), shape = shape, contentPadding = padding) { Text("Layout library", color = lettering) }
        PrimaryButton(apply, Modifier.weight(1f), shape = shape, contentPadding = padding) {
            Icon(painterResource(R.drawable.oh_check), null, Modifier.size(16.dp))
            Spacer(Modifier.width(3.dp))
            Text("Apply layout")
        }
    }
}
