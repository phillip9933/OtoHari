package app.otohari.listening

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.otohari.core.InfoStyle
import app.otohari.core.PlayerField
import app.otohari.core.PlayerTile
import app.otohari.core.TileAlign
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.DeckKeyFinish
import app.otohari.core.DeckKeyStyle

internal data class DeckKey(val style: DeckKeyStyle, val finish: DeckKeyFinish?, val tile: PlayerTile? = null,
                            val skinKey: String? = null, val depth: Int = 3, val lamp: Boolean = true)
internal val LocalDeckKey = compositionLocalOf<DeckKey?> { null }

@Composable
internal fun DeckAction(label: String, action: () -> Unit) {
    val key = LocalDeckKey.current
    val phone = LocalPhoneGridButton.current
    if (phone != null) PhoneGridControl(phone, phone.field.title, click = action)
    else if (key == null) Key(label, click = action)
    else DeckButton(key, label, click = action) { color ->
        Text(label, color = color, maxLines = 1, fontSize = 13.sp, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun DeckButton(key: DeckKey, label: String, modifier: Modifier = Modifier,
                        enabled: Boolean = true, active: Boolean = false,
                        click: () -> Unit, content: @Composable (Color) -> Unit) {
    val pulse = rememberPlayerPulse(key.tile, key.style)
    val input = remember { MutableInteractionSource() }
    val down by input.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    // Keep the focus and hit rectangle steady while the key travels.
    Box(modifier.fillMaxSize().onFocusChanged { focused = it.isFocused }
        .semantics(mergeDescendants = true) { contentDescription = label; if (active) selected = true }
        .clickable(interactionSource = input, indication = null, enabled = enabled, role = Role.Button, onClick = { pulse(); click() })
        .alpha(if (enabled) 1f else .48f)) {
        DeckFaceplate(key, down, focused, active, content)
    }
}

@Composable
internal fun DeckFaceplate(key: DeckKey, pressed: Boolean = false, focused: Boolean = false,
                           active: Boolean = false, content: @Composable (Color) -> Unit) {
    if (key.skinKey != null) return SkinKeyFace(key, pressed, focused, content)
    val style = key.style
    val look = key.tile?.appearance
    val caption = key.tile?.buttonLabel
    val faceColor = look?.buttonColor?.drop(1)?.toIntOrNull(16)
    val iconColor = look?.buttonIconColor?.drop(1)?.toIntOrNull(16)
    val glass = style == DeckKeyStyle.Glass || style == DeckKeyStyle.GlassRound
    val plain = style == DeckKeyStyle.Outline
    val recessed = style == DeckKeyStyle.Recessed
    val pushed = pressed || active && (style == DeckKeyStyle.Push || style == DeckKeyStyle.Rocker)
    val depth = when {
        pushed || plain || glass -> 0
        recessed -> 1
        style == DeckKeyStyle.Piano || style == DeckKeyStyle.Keycap -> 6
        else -> 3
    }
    val finish = key.finish ?: when (style) {
        DeckKeyStyle.Deck, DeckKeyStyle.Keycap, DeckKeyStyle.Push -> DeckKeyFinish.Silver
        DeckKeyStyle.Piano -> DeckKeyFinish.PianoBlack
        DeckKeyStyle.Rocker, DeckKeyStyle.Recessed -> DeckKeyFinish.Black
        else -> DeckKeyFinish.Graphite
    }
    val radius = when (style) {
        DeckKeyStyle.Round, DeckKeyStyle.GlassRound, DeckKeyStyle.Bar, DeckKeyStyle.Recessed -> 50
        DeckKeyStyle.Square, DeckKeyStyle.Piano -> 4
        DeckKeyStyle.Push, DeckKeyStyle.Deck -> 9
        else -> 20
    }
    val shape = RoundedCornerShape(radius)
    val light = if (focused || style == DeckKeyStyle.Lit && active) lime else Color.Unspecified
    val face = when {
        light != Color.Unspecified -> light
        faceColor != null -> Color(0xff000000.toInt() or faceColor)
        plain -> Color.Transparent
        else -> Color(0xff000000.toInt() or finish.face).copy(alpha = if (glass) .78f else 1f)
    }
    val fg = when {
        light != Color.Unspecified -> ink
        iconColor != null -> Color(0xff000000.toInt() or iconColor)
        faceColor != null -> if (face.luminance() > .33f) Color(0xff191b20) else Color(0xfffaf5e9)
        plain -> lettering
        finish.lightInk -> Color(0xfffaf5e9)
        else -> Color(0xff191b20)
    }
    val gradient = when {
        plain -> listOf(Color.Transparent, Color.Transparent)
        pushed || recessed -> listOf(Color(0x65000000), Color.Transparent, Color(0x24ffffff))
        style == DeckKeyStyle.Rocker -> listOf(Color(0x50ffffff), Color(0x63000000), Color(0x22ffffff))
        glass -> listOf(Color(0x40ffffff), Color.Transparent, Color(0x26000000))
        else -> listOf(Color(0x56ffffff), Color.Transparent, Color(0x36000000))
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(2.dp), contentAlignment = Alignment.Center) {
        val keyHeight = maxHeight
        val round = style == DeckKeyStyle.Round || style == DeckKeyStyle.GlassRound
        val ratio = when {
            round -> 1f
            look?.buttonOrientation == "vertical" -> .73f
            look?.buttonOrientation == "horizontal" -> 1.75f
            else -> null
        }
        val size = if (ratio != null) Modifier.aspectRatio(ratio) else Modifier.fillMaxSize()
        // Use the actual key face after aspect fit, not its full grid column.
        val faceWidth = if (ratio == null) maxWidth else minOf(maxWidth, maxHeight * ratio)
        val outer = size.background(if (plain) Color.Transparent else Color(0xaa080809), shape)
            .border(if (focused) 3.dp else 1.dp, if (focused) lettering else Color(0x58ffffff), shape)
            .padding(if (focused) 3.dp else 1.dp).padding(top = if (pushed) 3.dp else 0.dp, bottom = depth.dp)
        Box(outer, contentAlignment = Alignment.Center) {
            val cap = Modifier.fillMaxSize().clip(shape).background(face)
                .background(Brush.verticalGradient(gradient)).border(1.dp, Color(0x46ffffff), shape)
            Box(cap, contentAlignment = Alignment.Center) {
                if (caption.isNullOrBlank() || keyHeight < 42.dp) content(fg)
                else Column(Modifier.fillMaxSize().padding(vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val line: @Composable () -> Unit = {
                        val preferred = if (keyHeight >= 80.dp) 13f else 9f
                        val captionSize = with(androidx.compose.ui.platform.LocalDensity.current) {
                            val fit = ((faceWidth - 8.dp) / (.63f * caption.length)).toSp()
                            fit.value.coerceIn(9f, preferred).sp
                        }
                        Text(caption, color = fg, fontSize = captionSize, letterSpacing = 0.sp,
                            lineHeight = if (keyHeight >= 80.dp) 15.sp else 11.sp, fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (look?.labelPosition == "above") line()
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { content(fg) }
                    if (look?.labelPosition != "above") line()
                }
                if (active || style == DeckKeyStyle.Push || style == DeckKeyStyle.Lit)
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).width(14.dp).height(3.dp)
                        .background(if (active) Color(0xfffa6331) else Color(0x64000000), RoundedCornerShape(2.dp)))
            }
        }
    }
}

// Measure along the tile's height before rotating. This gives vertical captions
// the same wrapping, line reservation and right-to-left column order as 1.8.
private fun Modifier.captionOrientation(vertical: Boolean): Modifier = if (!vertical) this else
    layout { measurable, bounds ->
        val content = measurable.measure(bounds.copy(
            minWidth = bounds.minHeight, maxWidth = bounds.maxHeight,
            minHeight = bounds.minWidth, maxHeight = bounds.maxWidth
        ))
        layout(content.height, content.width) {
            val shift = (content.height - content.width) / 2
            content.placeWithLayer(shift, -shift) { rotationZ = 90f }
        }
    }

@Composable
internal fun DeckCaption(tile: PlayerTile, text: String, television: Boolean, modifier: Modifier = Modifier, hearth: Boolean = false) {
    val style = tile.infoStyle ?: InfoStyle.Plain
    val title = tile.field == PlayerField.Title
    val base = if (television) (if (title) 27 else 18) else if (title) 18 else 14
    val font = when (tile.appearance.textSize) {
        "large" -> base + 4
        "small" -> base - 2
        else -> base
    }
    val face = when (style) {
        InfoStyle.Display -> Color(0xff0f1919)
        InfoStyle.Label -> Color(0xffece5d3)
        else -> Color.Transparent
    }
    val fg = when (style) {
        InfoStyle.Display -> Color(0xffaefcde)
        InfoStyle.Label -> Color(0xff262323)
        InfoStyle.Engraved -> lettering
        else -> if (hearth) Color(0xfffff3dc) else if (title) lime else muted
    }
    val family = when (style) {
        InfoStyle.Sleeve -> FontFamily.Serif
        InfoStyle.Display, InfoStyle.Label -> FontFamily.Monospace
        else -> null
    }
    val inset = if (face == Color.Transparent) 0.dp else 8.dp
    val vertical = tile.appearance.textOrientation == "vertical"
    Box(modifier.fillMaxSize().padding(2.dp).background(face, RoundedCornerShape(5.dp))
        .clipToBounds().captionOrientation(vertical).padding(horizontal = inset),
        contentAlignment = when (tile.appearance.vAlign) {
            "start" -> Alignment.TopCenter
            "end" -> Alignment.BottomCenter
            else -> Alignment.Center
        }) {
        Text(text, Modifier.fillMaxWidth(), color = fg, fontFamily = family,
            textAlign = when (tile.align) {
                TileAlign.Start -> TextAlign.Start
                TileAlign.Center -> TextAlign.Center
                TileAlign.End -> TextAlign.End
            }, minLines = if (tile.appearance.reserveLines == true) tile.maxLines.coerceAtLeast(1) else 1,
            maxLines = if (tile.maxLines == 0) Int.MAX_VALUE else tile.maxLines, fontSize = font.sp, lineHeight = (font + 2).sp,
            letterSpacing = if (style == InfoStyle.Engraved) 1.sp else 0.sp,
            fontWeight = if (title) FontWeight.Bold else FontWeight.Normal, overflow = TextOverflow.Ellipsis)
    }
}
