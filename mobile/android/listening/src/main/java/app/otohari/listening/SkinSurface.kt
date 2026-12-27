package app.otohari.listening

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.otohari.core.*

internal val LocalPlayerSkin = compositionLocalOf<PlayerSkin?> { null }
internal val LocalSkinPlaying = compositionLocalOf { true }
internal val LocalSkinCover = compositionLocalOf<@Composable (Modifier) -> Unit> {
    { modifier -> Image(painterResource(R.drawable.skin_sample), null, modifier, contentScale = ContentScale.Crop) }
}

private val darkSkin = Palette(0x111815, 0x182324, 0xfff4e4, 0xf4e6ce, 0xffebbe)
private val coolSkin = Palette(0x0d2427, 0x153436, 0xfffdf3, 0xdddacf, 0xffebc2)
private val lightSkin = Palette(0xf5e6c9, 0xefdfc3, 0x122e29, 0x453936, 0x163e38)
private val paperCard = Palette(0xf8e5c9, 0xfff3df, 0x241711, 0x503726, 0x650f05)
private val amberCard = Palette(0x141510, 0x2d231b, 0xffbd6c, 0xffcd89, 0xffb95c)

internal fun skinPalette(surface: String?) = when (surface) {
    null, "theme" -> null
    "silver", "paper" -> lightSkin
    "leather", "petrol" -> coolSkin
    else -> darkSkin
}

@Composable
internal fun SkinTexture(surface: String, modifier: Modifier = Modifier.fillMaxSize()) {
    val image = when (surface) {
        "walnut" -> R.drawable.skin_walnut
        "silver" -> R.drawable.skin_metal
        "leather" -> R.drawable.skin_leather
        "paper" -> R.drawable.skin_paper
        else -> null
    }
    if (image != null) Image(painterResource(image), null, modifier, contentScale = ContentScale.Crop)
    else {
        val colors = when (surface) {
            "petrol" -> listOf(Color(0xff204849), Color(0xff09242b), Color(0xff03191d))
            "midnight" -> listOf(Color(0xff473053), Color(0xff141529), Color(0xff10393b))
            "graphite" -> listOf(Color(0xff404349), Color(0xff202229), Color(0xff111117))
            else -> listOf(panel, ink)
        }
        Spacer(modifier.background(Brush.linearGradient(colors)))
    }
}

@Composable
internal fun CardSample(card: String, modifier: Modifier) {
    val edge = RoundedCornerShape(if (card == "paper") 4.dp else 14.dp)
    val shine = when (card) {
        "paper" -> listOf(Color(0x45000000), Color(0x00ffffff), Color(0x24a35003))
        "amber" -> listOf(Color(0xff030909), Color(0xff312116), Color(0xff1c1009))
        "petrol" -> listOf(Color(0xff051a1b), Color(0xff0c282c), Color(0xff0b2025))
        else -> listOf(Color(0xff51425a), Color(0xff31324a), Color(0xff283749))
    }
    Box(modifier.clip(edge).border(1.dp, if (card == "frosted") Color(0x77ffffff) else Color(0x78000000), edge)) {
        if (card == "paper") SkinTexture("paper")
        Spacer(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to shine[0], (if (card == "paper") .07f else .45f) to shine[1], 1f to shine[2])))
    }
}

/** Draw beneath the controls. A wide, scattered custom layout never covers unrelated items. */
@Composable
internal fun BoxWithConstraintsScope.SkinCard(tiles: List<PlayerTile>, card: String): Dp {
    if (card == "none") return 0.dp
    val parts = tiles.filter { it.field.skinLayer == "card" }
    if (parts.isEmpty()) return 0.dp
    val dx = maxWidth / 30
    val dy = maxHeight / 40
    val l = parts.minOf { it.x }
    val t = parts.minOf { it.y }
    val r = parts.maxOf { it.x + it.w }
    val b = parts.maxOf { it.y + it.h }
    fun place(x: Int, y: Int, w: Int, h: Int) = Modifier.absoluteOffset(dx * x, dy * y)
        .size(dx * w, dy * h).zIndex(-50.5f)
    if (tiles.any { !it.backdrop && it.field.skinLayer != "card" && it.x < r && it.x + it.w > l && it.y < b && it.y + it.h > t }) {
        parts.forEach { CardSample(card, place(it.x, it.y, it.w, it.h)) }
        return 0.dp
    }
    CardSample(card, place(l, t, r - l, b - t))
    val title = parts.firstOrNull { it.field == PlayerField.Title } ?: return 0.dp
    val artist = parts.firstOrNull { it.field == PlayerField.Artist } ?: return 0.dp
    // Only reserve space when the two captions are stacked in a contiguous column.
    if (title.x != l || artist.x != l || title.y + title.h != artist.y ||
        minOf(title.w, artist.w) * dx.value < 220f || title.heading != null || artist.heading != null) return 0.dp
    val height = dy * (title.h + artist.h)
    val side = minOf(64.dp, height - 18.dp)
    if (side < 32.dp) return 0.dp
    LocalSkinCover.current(Modifier.absoluteOffset(dx * l + 10.dp, dy * title.y + (height - side) / 2)
        .size(side).clip(RoundedCornerShape(6.dp)).zIndex(-50.25f))
    return side + 10.dp
}

@Composable
internal fun SkinTile(tile: PlayerTile, coverInset: Dp, draw: @Composable (PlayerTile) -> Unit) {
    val skin = LocalPlayerSkin.current
    if (skin == null || skin.card == "none" || tile.field.skinLayer != "card") {
        draw(tile)
        return
    }
    val palette = when (skin.card) {
        "paper" -> paperCard
        "amber" -> amberCard
        else -> coolSkin
    }
    WithPalette(palette) {
        val type = tile.field
        val inset = if (type.metadata || type.progress) 8.dp else 0.dp
        val left = if (type == PlayerField.Title || type == PlayerField.Artist) coverInset else 0.dp
        Box(Modifier.fillMaxSize().padding(horizontal = inset).absolutePadding(left = left),
            contentAlignment = Alignment.Center) { draw(tile) }
    }
}

internal fun PlayerTile.skinDeckKey(art: GridArtwork?, skin: PlayerSkin?): DeckKey? {
    val material = skin?.keyFor(field)
    if (material != null && material != "original" && appearance.buttonColor == null) {
        return DeckKey(buttonStyle ?: DeckKeyStyle.Round, buttonFinish, this, material, skin.depth, skin.lamp)
    }
    return keyStyle(art)?.let { DeckKey(it, buttonFinish, this) }
}

@Composable
internal fun SkinKeyFace(key: DeckKey, pressed: Boolean, focused: Boolean, content: @Composable (Color) -> Unit) {
    val face = key.skinKey ?: return
    val primary = key.tile?.field?.centerKey == true
    val indicator = primary && key.lamp && face !in listOf("flat", "glass")
    val texture = when (face) {
        "silver" -> R.drawable.skin_silver
        "gold" -> R.drawable.skin_gold
        "graphite" -> R.drawable.skin_graphite
        "piano" -> if (primary) R.drawable.skin_orange else R.drawable.skin_key
        else -> null
    }
    val shape = if (face == "piano") RoundedCornerShape(10.dp) else CircleShape
    val foreground = key.tile?.appearance?.buttonIconColor?.removePrefix("#")?.toIntOrNull(16)?.let {
        Color(0xff000000.toInt() or it)
    } ?: when {
        face == "graphite" || face == "glass" -> Color.White
        face == "flat" -> if (primary) ink else lettering
        else -> Color(0xff1a120e)
    }
    val depth = key.depth.toFloat()
    Box(Modifier.fillMaxSize().padding(2.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.padding(vertical = if (indicator) 6.dp else 1.dp)
            .then(if (face == "piano") Modifier.fillMaxSize() else Modifier.aspectRatio(1f))
            .then(if (focused) Modifier.border(3.dp, lettering, shape) else Modifier)
            .graphicsLayer {
                scaleX = if (pressed) .97f - depth * .008f else 1f
                scaleY = scaleX
                translationY = if (pressed) depth.dp.toPx() else 0f
            }.clip(shape), contentAlignment = Alignment.Center) {
            if (texture != null) Image(painterResource(texture), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            else when (face) {
                "flat" -> if (primary) Spacer(Modifier.fillMaxSize().background(lettering))
                "glass" -> Spacer(Modifier.fillMaxSize().background(Brush.linearGradient(
                    listOf(Color(0x77eeeeff), Color(0x26233355)))).border(1.dp, Color(0x99ccccff), shape))
                else -> Spacer(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    listOf(Color.White, Color(0xffd7c7a7)))).border(2.dp, Color(0xff736859), shape))
            }
            if (pressed) Spacer(Modifier.fillMaxSize().background(Color(0x29000000)))
            Box(Modifier.fillMaxSize(.78f), contentAlignment = Alignment.Center) { content(foreground) }
        }
        if (indicator) {
            val lamp = if (LocalSkinPlaying.current || pressed) listOf(Color.White, Color(0xffffa114), Color(0xff642100))
                else listOf(Color(0xff70503a), Color(0xff392818), Color(0xff100d04))
            Box(Modifier.align(Alignment.BottomCenter).size(7.dp).background(Brush.radialGradient(lamp), CircleShape))
        }
    }
}
