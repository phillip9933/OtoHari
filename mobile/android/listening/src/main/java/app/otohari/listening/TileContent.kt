package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.PlayerTile
import app.otohari.core.PlayerField
import app.otohari.core.TileAlign

internal val PlayerTile.frameInsideKey get() = field.button && field != PlayerField.Rating &&
    field != PlayerField.UpNext && (appearance.contentWidth != null || appearance.vAlign != null)

/** The selection frame stays on the whole grid tile, including padding and labels. */
@Composable
internal fun TileContent(tile: PlayerTile, content: @Composable () -> Unit) {
    val caption = tile.buttonLabel.takeUnless { tile.field.button }
    val glyph = tile.appearance.glyph.takeUnless { tile.field.button || it == "default" || it == "none" }
    if (tile.rim != null || (tile.appearance.contentWidth == null && caption == null && glyph == null &&
        (tile.field.metadata || tile.appearance.vAlign == null))) {
        content()
        return
    }
    val horizontal = when (tile.align) {
        TileAlign.Start -> -1f
        TileAlign.Center -> 0f
        TileAlign.End -> 1f
    }
    val vertical = when (tile.appearance.vAlign) {
        "start" -> -1f
        "end" -> 1f
        else -> 0f
    }
    val width = (tile.appearance.contentWidth ?: 100) / 100f
    Box(Modifier.fillMaxSize(), contentAlignment = BiasAlignment(horizontal, vertical)) {
        Column(Modifier.fillMaxWidth(width), horizontalAlignment = BiasAlignment.Horizontal(horizontal)) {
            val above = tile.appearance.labelPosition == "above"
            if (caption != null && above) TileCaption(caption)
            Row(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalAlignment = BiasAlignment.Vertical(vertical)) {
                if (glyph != null) {
                    LayoutGlyph(glyph, lettering, Modifier.size((tile.iconSize ?: 18).dp))
                    Spacer(Modifier.width(4.dp))
                }
                Box(Modifier.weight(1f), contentAlignment = BiasAlignment(horizontal, vertical)) { content() }
            }
            if (caption != null && !above) TileCaption(caption)
        }
    }
}

@Composable
private fun TileCaption(text: String) {
    Text(text, color = muted, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Only local marks from the file format's allowlist. The action and spoken button title never change. */
@Composable
internal fun LayoutGlyph(name: String, color: Color, modifier: Modifier) {
    val vector = when (name) {
        "play" -> R.drawable.oh_play
        "skip-back" -> R.drawable.oh_skip_back
        "skip-forward" -> R.drawable.oh_skip_forward
        "shuffle" -> R.drawable.oh_shuffle
        "repeat" -> R.drawable.oh_repeat
        "heart" -> R.drawable.oh_heart
        "star" -> R.drawable.oh_star
        "disc" -> R.drawable.oh_disc_3
        "music" -> R.drawable.oh_eighth_note
        "user-round" -> R.drawable.oh_user_round
        "list" -> R.drawable.oh_list
        "plus" -> R.drawable.oh_plus
        "download" -> R.drawable.oh_download
        "settings" -> R.drawable.oh_sliders_horizontal
        "chevron-down" -> R.drawable.oh_chevron_down
        "volume" -> R.drawable.oh_volume_2
        else -> null
    }
    val square = modifier.aspectRatio(1f)
    if (vector != null) Icon(painterResource(vector), null, square, tint = color)
    else if (name == "cast") TransportGlyph(Transport.Cast, color, square, false)
    else Canvas(square) {
        val unit = size.minDimension / 24f
        val stroke = Stroke(1.8f * unit)
        fun line(x: Int, y: Int, x2: Int, y2: Int) {
            drawLine(color, Offset(x * unit, y * unit), Offset(x2 * unit, y2 * unit), stroke.width, StrokeCap.Round)
        }
        fun triangle(x: Int, delta: Int, radius: Int) {
            line(x, 12 - radius, x + delta, 12)
            line(x + delta, 12, x, 12 + radius)
            line(x, 12 + radius, x, 12 - radius)
        }
        fun frame() = drawRoundRect(color, Offset(2 * unit, 2 * unit), Size(20 * unit, 20 * unit),
            CornerRadius(3 * unit), style = stroke)
        when (name) {
            "square-play", "circle-play" -> {
                if (name == "square-play") frame() else drawCircle(color, 10 * unit, style = stroke)
                triangle(10, 6, 4)
            }
            "album" -> {
                frame()
                line(7, 3, 7, 21)
                drawCircle(color, 3 * unit, Offset(14 * unit, 12 * unit), style = stroke)
            }
            "type" -> {
                line(4, 7, 4, 4)
                line(4, 4, 20, 4)
                line(20, 4, 20, 7)
                line(12, 4, 12, 20)
                line(8, 20, 16, 20)
            }
            "rewind" -> { triangle(11, -8, 7); triangle(21, -8, 7) }
            "fast-forward" -> { triangle(3, 8, 7); triangle(13, 8, 7) }
        }
    }
}
