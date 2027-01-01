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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.otohari.core.PlayerField
import app.otohari.core.PlayerTile
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.DeckKeyFinish
import app.otohari.core.DeckKeyStyle

internal data class DeckKey(val style: DeckKeyStyle, val finish: DeckKeyFinish?, val tile: PlayerTile? = null,
                            val skinKey: String? = null, val depth: Int = 3, val lamp: Boolean = true,
                            val classicPush: Boolean = false) {
    val vectorMarks get() = classicPush || tile?.keyArt != null
}
internal val LocalDeckKey = compositionLocalOf<DeckKey?> { null }

@Composable
internal fun DeckAction(label: String, action: () -> Unit) {
    val key = LocalDeckKey.current
    val phone = LocalPhoneGridButton.current
    if (phone != null) PhoneGridControl(phone, phone.field.title, click = action)
    else if (key == null) Key(label, click = action)
    else DeckButton(key, label, click = action) { color ->
        if (key.tile != null && (key.tile.keyArt != null || key.tile.buttonLabel != null) && key.tile.hasPhoneFace) PhoneGridFace(key.tile, tint = color)
        else Text(label, color = color, maxLines = 1, fontSize = 13.sp, overflow = TextOverflow.Ellipsis)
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
        if (key.tile != null && key.tile.frameInsideKey) TileContent(key.tile) {
            DeckFaceplate(key, down, focused, active, content)
        } else DeckFaceplate(key, down, focused, active, content)
    }
}

@Composable
internal fun DeckFaceplate(key: DeckKey, pressed: Boolean = false, focused: Boolean = false,
                           active: Boolean = false, content: @Composable (Color) -> Unit) {
    val tile = key.tile
    val glyph = tile?.appearance?.glyph
    if (glyph == null || glyph == "default") KeyFace(key, pressed, focused, active, content)
    else KeyFace(key, pressed, focused, active) { tint ->
        if (glyph == "none") {
            Text(tile.buttonLabel ?: tile.displayTitle, color = tint, fontSize = 12.sp, lineHeight = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            val size = if (tile.appearance.iconMode == "fill") Modifier.fillMaxSize(.58f)
                else Modifier.size((tile.iconSize ?: 24).dp)
            LayoutGlyph(glyph, tint, size)
        }
    }
}

@Composable
private fun KeyFace(key: DeckKey, pressed: Boolean, focused: Boolean, active: Boolean,
                    content: @Composable (Color) -> Unit) {
    val art = key.tile?.keyArt
    if (key.tile != null && art != null) return ArtKeyFace(key.tile, art, pressed, focused, active, content)
    if (key.skinKey != null) return SkinKeyFace(key, pressed, focused, content)
    if (key.classicPush) return ClassicPushFace(key, pressed, focused, active, content)
    val style = key.style
    val look = key.tile?.appearance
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
                KeyLegend(key.tile, faceWidth, keyHeight, fg, content)
                if (active || style == DeckKeyStyle.Push || style == DeckKeyStyle.Lit)
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).width(14.dp).height(3.dp)
                        .background(if (active) Color(0xfffa6331) else Color(0x64000000), RoundedCornerShape(2.dp)))
            }
        }
    }
}

@Composable
internal fun KeyLegend(tile: PlayerTile?, faceWidth: Dp, keyHeight: Dp, fg: Color, content: @Composable (Color) -> Unit) {
    val caption = tile?.buttonLabel?.takeUnless { tile.appearance.glyph == "none" }
    val look = tile?.appearance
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
}
