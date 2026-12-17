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

// A local illustration keeps the editor representative even without a library or network.
@Composable
internal fun SampleSunset() {
    Canvas(Modifier.aspectRatio(1f)) {
        val s = size.minDimension
        drawRect(Brush.linearGradient(listOf(Color(0xffdc9992), Color(0xff906077))))
        drawCircle(Color(0xffffcc91), s * .09f, Offset(s * .81f, s * .32f))
        for (i in 0..18) {
            val t = i / 18f
            val ridge = Path().apply {
                moveTo(0f, s * (.56f + t * .39f))
                cubicTo(s * .5f, s * (.73f - t * .08f), s * .57f, s * (.13f + t * .5f), s, s * (.4f + t * .48f))
                lineTo(s, s)
                lineTo(0f, s)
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
    if (field.metadata) {
        val text = when (field) {
            PlayerField.Elapsed -> "1:24"
            PlayerField.Duration -> "3:42"
            PlayerField.Remaining -> "−2:18"
            else -> if (preview) tile.caption("Midnight Lines", "Mira", "Night Signals", 0, 12)
                else tile.caption("Track Title", "Artist Name", "Album Title", 0, 12)
        }
        DeckCaption(tile, text, television = false)
        return
    }
    val glyph = when (field) {
        PlayerField.Previous -> R.drawable.oh_skip_back
        PlayerField.Next -> R.drawable.oh_skip_forward
        PlayerField.Toggle, PlayerField.Pause -> if (tile.playIcon) R.drawable.oh_pause else R.drawable.oh_pause_filled
        PlayerField.Play -> if (tile.playIcon) R.drawable.oh_play else R.drawable.oh_play_filled
        PlayerField.Repeat -> R.drawable.oh_repeat
        PlayerField.Shuffle -> R.drawable.oh_shuffle
        PlayerField.Lyrics -> R.drawable.oh_mic_vocal
        PlayerField.Queue -> R.drawable.oh_list_music
        PlayerField.Favorite -> R.drawable.oh_heart
        PlayerField.More -> R.drawable.oh_ellipsis_vertical
        PlayerField.Playlist -> R.drawable.oh_list_plus
        PlayerField.Sleep -> R.drawable.oh_timer
        PlayerField.Levels -> R.drawable.oh_audio_lines
        PlayerField.Settings -> R.drawable.oh_sliders_horizontal
        PlayerField.Download -> R.drawable.oh_download
        PlayerField.Close -> R.drawable.oh_chevron_down
        PlayerField.TrackRadio -> R.drawable.oh_radio
        else -> null
    }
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
                PlayerField.QueuePanel -> "Play queue\n\n♫   Midnight\n\n02   Daylight\n\n03   After Hours"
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
