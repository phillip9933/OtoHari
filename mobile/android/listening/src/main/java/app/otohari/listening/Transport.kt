package app.otohari.listening

import app.otohari.core.InterfaceLabel
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.playback.LibraryPlayer

internal enum class Transport { Previous, Rewind, Play, Pause, Stop, Retry, Forward, Next, Shuffle, Queue, Repeat, RepeatOne, Close, Favorite, More, Radio, Lyrics, Cast, Visuals, Download, Downloaded }

@Composable
internal fun ShuffleButton(library: LibraryPlayer, index: Int, glyph: Int? = null) {
    val language = LocalLanguage.current.active
    val order by library.upcoming.collectAsState()
    TransportKey(if (order.shuffled) language[InterfaceLabel.RestoreOrder] else language[InterfaceLabel.ShuffleUpcoming], Transport.Shuffle,
        enabled = order.canToggle(index), active = order.shuffled, glyph = glyph, click = library::toggleShuffle)
}

@Composable
internal fun TransportKey(label: String, icon: Transport, modifier: Modifier = Modifier,
                          primary: Boolean = false, enabled: Boolean = true,
                          active: Boolean = false, glyph: Int? = null, outline: Boolean = false, click: () -> Unit) {
    val phone = LocalPhoneGridButton.current
    if (phone != null) {
        PhoneGridControl(phone, label, modifier, icon, active, enabled, click = click)
        return
    }
    val key = LocalDeckKey.current
    if (key != null) {
        DeckButton(key, label, modifier, enabled, active, click) { color ->
            DeckTransportGlyph(key, icon, color, glyph, primary, outline)
            if (icon == Transport.RepeatOne && !key.vectorMarks)
                Text("1", color = color, fontSize = 9.sp, lineHeight = 10.sp, modifier = Modifier.clearAndSetSemantics {})
        }
        return
    }
    var focused by remember { mutableStateOf(false) }
    val color = when {
        !enabled -> muted.copy(alpha = .4f)
        focused -> ink
        primary -> actionInk
        active -> lime
        else -> lettering
    }
    Surface(onClick = click, enabled = enabled, shape = CircleShape,
        color = when { focused -> lettering; primary -> actionFill; LocalTelevision.current -> panel; else -> phoneRaised },
        modifier = modifier.size(if (primary) 56.dp else 44.dp)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = label
                if (icon == Transport.Shuffle) selected = active
            }) {
        Box(contentAlignment = Alignment.Center) {
            TransportGlyph(icon, color, Modifier.size(glyph?.dp ?: if (primary) 28.dp else 24.dp), primary, outline)
            if (icon == Transport.RepeatOne)
                Text("1", color = color, fontSize = 9.sp, lineHeight = 10.sp, modifier = Modifier.clearAndSetSemantics {})
            if (icon == Transport.Rewind || icon == Transport.Forward)
                Text("10", color = color, fontWeight = FontWeight.Bold, fontSize = 10.sp,
                    lineHeight = 12.sp, modifier = Modifier.padding(top = 2.dp).clearAndSetSemantics {})
        }
    }
}

@Composable
internal fun DeckTransportGlyph(key: DeckKey, icon: Transport, color: androidx.compose.ui.graphics.Color,
                                glyph: Int?, primary: Boolean, outline: Boolean) {
    val size = if (key.tile?.appearance?.iconMode == "fill") Modifier.fillMaxSize(.58f)
        else Modifier.size(glyph?.dp ?: if (primary) 28.dp else if (key.vectorMarks) 20.dp else 24.dp)
    if (key.vectorMarks) {
        // The icon reflects live playback state even when the tile is a toggle.
        val id = when (icon) {
            Transport.Previous -> R.drawable.oh_skip_back
            Transport.Next -> R.drawable.oh_skip_forward
            Transport.Play -> if (outline) R.drawable.oh_play else R.drawable.oh_play_filled
            Transport.Pause -> if (outline) R.drawable.oh_pause else R.drawable.oh_pause_filled
            Transport.RepeatOne -> R.drawable.oh_repeat_1
            Transport.Repeat, Transport.Shuffle, Transport.Queue, Transport.Lyrics,
            Transport.More, Transport.Close -> key.tile?.phoneGlyph()
            Transport.Radio, Transport.Visuals, Transport.Download -> key.tile?.takeIf { it.keyArt != null }?.phoneGlyph()
            else -> null
        }
        if (id != null) return Icon(painterResource(id), null, size.aspectRatio(1f), tint = color)
    }
    TransportGlyph(icon, color, size.aspectRatio(1f), primary, outline)
}

@Composable
internal fun TransportGlyph(icon: Transport, color: androidx.compose.ui.graphics.Color, modifier: Modifier,
                            primary: Boolean, outline: Boolean = false) {
    Canvas(modifier) {
        val unit = size.width / 24
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(x: Int, y: Int, endX: Int, endY: Int) =
            drawLine(color, point(x,y), point(endX,endY), unit * 2, StrokeCap.Round)
        fun head(x: Int, y: Int) {
            line(x - 3, y - 3, x, y)
            line(x - 3, y + 3, x, y)
        }
        val mirrored = icon == Transport.Previous || icon == Transport.Rewind
        scale(if (mirrored) -1f else 1f, 1f) {
            when (icon) {
                Transport.Download, Transport.Downloaded -> {
                    if (icon == Transport.Download) {
                        line(12, 3, 12, 15)
                        line(7, 10, 12, 15)
                        line(12, 15, 17, 10)
                    } else {
                        line(5, 10, 10, 15)
                        line(10, 15, 19, 5)
                    }
                    line(3, 16, 3, 20)
                    line(3, 20, 21, 20)
                    line(21, 20, 21, 16)
                }
                Transport.Visuals -> {
                    line(2, 11, 2, 13)
                    line(6, 6, 6, 18)
                    line(10, 3, 10, 21)
                    line(14, 9, 14, 15)
                    line(18, 5, 18, 19)
                    line(22, 10, 22, 14)
                }
                Transport.Cast -> {
                    line(2, 9, 2, 4)
                    line(2, 4, 22, 4)
                    line(22, 4, 22, 20)
                    line(22, 20, 15, 20)
                    drawCircle(color, 1.8f * unit, point(3, 19))
                    for (r in listOf(5, 9)) drawArc(color, -90f, 90f, false, point(3 - r, 19 - r),
                        androidx.compose.ui.geometry.Size(unit * r * 2, unit * r * 2), style = Stroke(2 * unit))
                }
                Transport.Previous, Transport.Next, Transport.Play -> {
                    val x = if (primary) 6 else 4
                    drawPath(Path().apply {
                        moveTo(x * unit, 4 * unit)
                        lineTo((x + 13) * unit, 12 * unit)
                        lineTo(x * unit, 20 * unit)
                        close()
                    }, color, style = if (outline && icon == Transport.Play) Stroke(2 * unit)
                        else androidx.compose.ui.graphics.drawscope.Fill)
                    if (icon != Transport.Play) line(19, 5, 19, 19)
                }
                Transport.Stop -> drawRect(color, point(5,5), androidx.compose.ui.geometry.Size(14 * unit, 14 * unit))
                Transport.Pause -> for (x in listOf(8,16))
                    drawLine(color, point(x,5), point(x,19), 4 * unit, StrokeCap.Round)
                Transport.Rewind, Transport.Forward, Transport.Retry -> {
                    drawArc(color, -50f, 315f, false, point(3,4),
                        androidx.compose.ui.geometry.Size(18 * unit,18 * unit), style = Stroke(2 * unit, cap = StrokeCap.Round))
                    head(13,4)
                }
                Transport.Repeat, Transport.RepeatOne -> {
                    line(3, 11, 3, 6); line(3, 6, 20, 6); head(20, 6)
                    line(21, 13, 21, 18); line(21, 18, 4, 18)
                    line(7, 15, 4, 18); line(7, 21, 4, 18)
                }
                Transport.Close -> {
                    line(5, 9, 12, 16); line(12, 16, 19, 9)
                }
                Transport.More -> for (x in listOf(5, 12, 19)) drawCircle(color, unit * 2, point(x, 12))
                Transport.Favorite -> drawPath(Path().apply {
                    moveTo(12 * unit, 21 * unit)
                    cubicTo(-8 * unit, 8 * unit, 8 * unit, -2 * unit, 12 * unit, 7 * unit)
                    cubicTo(16 * unit, -2 * unit, 32 * unit, 8 * unit, 12 * unit, 21 * unit)
                    close()
                }, color, style = Stroke(2 * unit))
                Transport.Lyrics -> {
                    for (y in listOf(5, 12, 19)) {
                        drawCircle(color, 1.5f * unit, point(4, y))
                        line(9, y, if (y == 19) 16 else 21, y)
                    }
                }
                Transport.Radio -> {
                    drawCircle(color, 2.5f * unit)
                    for (radius in listOf(6f, 10f)) {
                        for (angle in listOf(-45f, 135f)) {
                            drawArc(color, angle, 90f, false, Offset(12 - radius, 12 - radius) * unit,
                                androidx.compose.ui.geometry.Size(radius * 2, radius * 2) * unit,
                                style = Stroke(1.8f * unit, cap = StrokeCap.Round))
                        }
                    }
                }
                Transport.Queue -> {
                    line(3, 5, 21, 5); line(3, 12, 12, 12); line(3, 19, 12, 19)
                    drawPath(Path().apply {
                        moveTo(16 * unit, 10 * unit); lineTo(23 * unit, 15 * unit)
                        lineTo(16 * unit, 20 * unit); close()
                    }, color)
                }
                Transport.Shuffle -> {
                    line(3, 6, 6, 6); line(6, 6, 9, 9)
                    line(3, 18, 6, 18); line(6, 18, 16, 6); line(16, 6, 21, 6); head(21, 6)
                    line(13, 14, 16, 18); line(16, 18, 21, 18); head(21, 18)
                }
            }
        }
    }
}
