package app.otohari.listening

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.PlayerField
import app.otohari.core.PlayerTile

// The walnut template spans 18/30 of the screen. Keep all five actions on
// phones, and retain the compact rating picker when a custom tile is narrow.
internal fun DeckKey.starCount(width: Dp) = if (width >= (if (vectorMarks) 160.dp else 220.dp)) 5 else 1

@Composable
internal fun ClassicMark(tile: PlayerTile, tint: Color, lit: Boolean, compactValue: Int?) {
    val id = when {
        tile.field == PlayerField.Favorite -> if (lit) R.drawable.oh_heart_filled else R.drawable.oh_heart
        lit -> R.drawable.oh_star_filled
        else -> R.drawable.oh_star
    }
    if (compactValue != null && lit) {
        Text("★$compactValue", color = tint, fontSize = 12.sp, maxLines = 1,
            modifier = Modifier.clearAndSetSemantics {})
    } else {
        val size = if (tile.appearance.iconMode == "fill") Modifier.fillMaxSize(.58f)
            else Modifier.size((tile.iconSize ?: 20).dp)
        Icon(painterResource(id), null, size, tint = tint)
    }
}

/** Only the cap moves. The surrounding DeckButton owns the full tile hit area. */
@Composable
internal fun ClassicPushFace(key: DeckKey, pressed: Boolean, focused: Boolean, active: Boolean,
                             content: @Composable (Color) -> Unit) {
    val field = key.tile?.field
    val edge = when (field) {
        PlayerField.Toggle, PlayerField.Play, PlayerField.Pause -> 66.dp
        PlayerField.Previous, PlayerField.Next -> 48.dp
        PlayerField.Rating -> 34.dp
        else -> 38.dp
    }
    val shape = RoundedCornerShape(3.dp)
    val dark = Color(0xff171613)
    val down = pressed || active && field != PlayerField.Rating
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth - 3.dp, maxHeight - 3.dp, edge).coerceAtLeast(0.dp)
        val px = with(LocalDensity.current) { side.toPx() }
        val face = Brush.linearGradient(
            0f to Color(0x88ffffff), .18f to Color(0x20ffffff), .48f to Color.Transparent,
            .84f to Color(0x22000000), .86f to Color(0x77000000), 1f to Color(0x55000000),
            start = Offset.Zero, end = Offset(px * .07f, px))
        Box(Modifier.size(side).background(dark, shape)
            .then(if (focused) Modifier.border(2.dp, lettering, shape) else Modifier)
            .padding(if (focused) 2.dp else 1.dp)) {
            Box(Modifier.fillMaxSize().padding(top = if (down) 2.dp else 0.dp, bottom = if (down) 0.dp else 2.dp)
                .clip(shape).background(Color(0xffcac6b9)).background(face)
                .border(1.dp, if (down) Color(0x55000000) else Color(0x60ffffff), shape),
                contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.satin_grain), null, Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop, alpha = .16f)
                // Leave an inset around the glyph when a small preview or a
                // resized tile compresses the cap. Keep explicit fill sizing.
                val glyph = if ((side < edge || px < 24f) && key.tile?.appearance?.iconMode != "fill")
                    Modifier.sizeIn(maxWidth = side * .68f, maxHeight = side * .68f)
                else Modifier
                Box(glyph, contentAlignment = Alignment.Center) { content(Color(0xff292826)) }
                if (active) {
                    Spacer(Modifier.align(Alignment.TopCenter).padding(top = 2.dp).fillMaxWidth(.26f).height(2.dp)
                        .background(if (field == PlayerField.Rating) dark else Color(0xffa34c0f), RoundedCornerShape(1.dp)))
                }
            }
        }
    }
}
