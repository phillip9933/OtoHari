package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.delay
import kotlin.math.sin

@Composable
internal fun isRendering(player: Player): Boolean {
    var running by remember(player) { mutableStateOf(player.isPlaying) }
    DisposableEffect(player) {
        val observer = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { running = isPlaying }
        }
        player.addListener(observer)
        running = player.isPlaying
        onDispose { player.removeListener(observer) }
    }
    return running
}

@Composable
internal fun MechanicalArtwork(account: DroppedNeedle.Session, library: LibraryPlayer, track: Track,
                        mode: Visualizer, modifier: Modifier, interactive: Boolean, layout: GridArtwork?) {
    val savedSpeed by library.preferences.recordSpeed.collectAsState()
    val speed = remember(layout, savedSpeed) { layout?.effectiveSpeed(savedSpeed) ?: savedSpeed }
    val player = library.player
    val running = isRendering(player)
    var progress by remember(track) { mutableDoubleStateOf(0.0) }
    LaunchedEffect(player, track) {
        while (true) {
            val total = library.duration
            progress = if (total > 0) player.currentPosition.toDouble() / total else 0.0
            delay(500)
        }
    }
    if (mode.cassette || mode.disc) {
        MediaDeck(account, library, track, mode, modifier, running, progress, interactive, layout)
        return
    }
    var angle by remember(track.artworkId) { mutableDoubleStateOf(0.0) }
    LaunchedEffect(running, speed, track.artworkId) {
        if (!running || speed.rpm == 0.0 || coroutineContext[MotionDurationScale]?.scaleFactor == 0f)
            return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                angle = speed.advance(angle, (now - last) / 1e9)
                last = now
            }
        }
    }
    Turntable(modifier.semantics { contentDescription = mode.title }, mode, layout, progress, running,
        rotation = { angle.toFloat() }) { cover -> Cover(account, track, cover, library.downloads) }
}

@Composable
internal fun SampleTurntable(mode: Visualizer, layout: GridArtwork) {
    Turntable(Modifier.aspectRatio(1f), mode, layout, .38, false, rotation = { 0f }) { cover ->
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.oh_evergreen), null, cover)
    }
}

// Share the record diameter, grooving and spindle offsets between the picker and playback.
@Composable
private fun Turntable(modifier: Modifier, mode: Visualizer, layout: GridArtwork?, progress: Double,
                      running: Boolean, rotation: () -> Float, cover: @Composable (Modifier) -> Unit) {
    if (layout?.classicWalnut == true) {
        ClassicTurntable(modifier, layout, progress, running, rotation, cover)
        return
    }
    val accent = lime
    val light = actionFill
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            scale(size.minDimension / 1000f, pivot = Offset.Zero) { chassis(mode, running, layout, accent, light) }
        }
        val full = layout?.fullRecord == true
        val diameter = if (full) .738f else .284f
        cover(Modifier.fillMaxSize(diameter).graphicsLayer {
            translationX = -size.width * (.082f / diameter)
            translationY = size.height * (.015f / diameter)
            rotationZ = rotation()
        }.clip(CircleShape))
        Canvas(Modifier.fillMaxSize()) {
            scale(size.minDimension / 1000f, pivot = Offset.Zero) {
                if (full) grooves(layout.roomDeck)
                pickup(progress, layout, light)
            }
        }
    }
}

private val spindle = Offset(418f, 515f)
private val pivotPoint = Offset(870f, 166f)
private val steel = listOf(Color(0xff454749), Color(0xffc7c8c7), Color.White, Color(0xff797a78), Color(0xff27282a))

private val GridArtwork?.roomDeck get() = this?.deckDesign == "listening-room"

private fun DrawScope.grooves(room: Boolean) {
    if (room) {
        drawCircle(Brush.radialGradient(0f to Color.Transparent, .4f to Color.Transparent,
            .48f to Color(0x24151718), .93f to Color(0x61151718), 1f to Color(0xff151718), center = spindle, radius = 375f),
            375f, spindle)
        repeat(21) { i ->
            drawCircle(Color(0x66060805), 166f + i * 10, spindle, style = Stroke(3f))
            drawCircle(Color(0x38909988), 169f + i * 10, spindle, style = Stroke(1.5f))
        }
        return
    }
    repeat(52) { i ->
        drawCircle(if (i % 11 == 0) Color(0x32000000) else Color(0x13ffffff),
            164f + i * 4, spindle, style = Stroke(if (i % 11 == 0) 4f else 1.4f))
    }
}

private fun DrawScope.chassis(mode: Visualizer, running: Boolean, layout: GridArtwork?, accent: Color, light: Color) {
    val halo = if (layout?.halo == true) accent else null
    val walnut = mode == Visualizer.Walnut
    val ivory = mode == Visualizer.Ivory
    val finish = when {
        layout?.finish == "silver" -> listOf(Color(0xffe5ebed), Color(0xffadb9be), Color(0xff69767e))
        layout?.finish == "cobalt" -> listOf(Color(0xff729acd), Color(0xff4171a9), Color(0xff1e3558))
        layout?.finish == "berry" -> listOf(Color(0xffee6fa2), Color(0xffca267a), Color(0xff631242))
        layout?.finish == "theme" -> listOf(accent, lerp(accent, Color.Black, .42f), lerp(accent, Color.Black, .76f))
        walnut -> listOf(Color(0xffa56d46), Color(0xff79452d), Color(0xff422114))
        ivory -> listOf(Color(0xfff4ebd9), Color(0xffdbd0b9), Color(0xffa69e91))
        else -> listOf(Color(0xff424953), Color(0xff212733), Color(0xff0e1117))
    }
    // All geometry here uses the scaled 1000-unit deck, including the background.
    drawRect(Brush.linearGradient(finish, Offset.Zero, Offset(420f, 1080f)), size = Size(1000f, 1000f))
    if (walnut) repeat(200) { i ->
        val y = i * 5f + sin(i * 2.3f) * 2
        drawLine(if (i % 3 == 0) Color(0x16ffda9e) else Color(0x1c1b0901),
            Offset(0f, y), Offset(1000f, y + 4 * sin(i * .29f)), 1 + i % 4f)
    }
    if (halo != null) {
        drawRect(Color(0xff09090e).copy(alpha = if (layout?.finish == null) 1f else .56f), size = Size(1000f, 1000f))
        drawCircle(Brush.radialGradient(0f to halo, .65f to halo.copy(alpha = .85f),
            .7f to halo.copy(alpha = .37f), 1f to Color.Transparent, center = spindle, radius = 610f), 610f, spindle)
        drawCircle(halo, 401f, spindle)
    }
    if (layout.roomDeck) {
        drawCircle(Color(0x72000000), 414f, spindle + Offset(0f, 10f))
        drawCircle(Color(0xff23271f), 410f, spindle)
        drawCircle(Color(0xff272c25), 398f, spindle)
        // Fine graduations around the matte platter, every three degrees.
        val interval = (2 * Math.PI * 388 / 120).toFloat()
        drawCircle(Color(0xff575e50), 388f, spindle,
            style = Stroke(20f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, interval - 4f))))
        drawCircle(Color(0xff181b17), 378f, spindle)
    } else {
        drawCircle(Color(0x68000000), 399f, spindle + Offset(0f, 12f))
        drawCircle(Brush.linearGradient(steel, Offset.Zero, Offset(540f, 920f)), 395f, spindle)
        drawCircle(Color(0xff15151b), 385f, spindle)
    }
    drawCircle(Brush.sweepGradient(listOf(Color(0xff0c0c11), Color(0xff191a20), Color(0xff393941),
        Color(0xff17181d), Color(0xff090a0d), Color(0xff151518), Color(0xff36373b),
        Color(0xff1b1b20), Color(0xff0c0c11)), spindle), 375f, spindle)
    grooves(layout.roomDeck)
    drawCircle(Color(0xff07070a), 156f, spindle)
    drawCircle(Color(0xffd3ba92), 145f, spindle)
    if (layout.roomDeck) {
        val lamp = Offset(68f, 928f)
        if (running) drawCircle(Brush.radialGradient(listOf(light, Color.Transparent), lamp, 31f), 31f, lamp)
        drawCircle(Color(0xff171f22), 12f, lamp)
        drawCircle(if (running) light else Color(0xff687274), 8f, lamp)
        return
    }
    // Recessed speed selector and pilot lamp.
    drawCircle(Color(0x66000000), 54f, Offset(880f, 891f))
    drawCircle(Brush.linearGradient(steel, Offset(834f, 848f), Offset(918f, 912f)), 49f, Offset(880f, 884f))
    drawCircle(Color(0xff252425), 39f, Offset(880f, 884f))
    drawLine(Color.White, Offset(880f, 850f), Offset(880f, 868f), 5f)
    drawCircle(Color(0xff202220), 13f, Offset(784f, 891f))
    drawCircle(if (running) Color(0xffc4f07a) else Color(0xff6f766a), 8f, Offset(784f, 891f))
}

private fun DrawScope.pickup(progress: Double, layout: GridArtwork?, light: Color) {
    if (layout.roomDeck) {
        for (radius in listOf(22f, 40f, 48f)) drawCircle(Color(0x66131a14), radius, spindle, style = Stroke(2f))
        drawCircle(Brush.radialGradient(listOf(Color(0xffedf2ed), Color(0xff777f75), Color(0xff242923)),
            spindle - Offset(3f, 4f), 16f), 13f, spindle)
    } else {
        drawCircle(Color.Black, 17f, spindle)
        drawCircle(Brush.linearGradient(steel, Offset(408f, 504f), Offset(425f, 525f)), 13f, spindle)
    }
    if (layout?.armDesign == "listening-room") return roomArm(progress, light)
    val angle = RecordSpeed.armAngle(progress).toFloat()
    drawCircle(Color(0x77000000), 86f, pivotPoint + Offset(0f, 8f))
    drawCircle(Brush.linearGradient(steel, Offset(810f, 100f), Offset(926f, 232f)), 81f, pivotPoint)
    drawCircle(Color(0xff19191c), 63f, pivotPoint)
    rotate(angle, pivotPoint) {
        drawLine(Color(0x80000000), Offset(890f, 160f), Offset(890f, 739f), 24f)
        drawLine(Brush.horizontalGradient(steel, 858f, 882f), Offset(870f, 84f), Offset(870f, 710f), 24f)
        drawRoundRect(Brush.horizontalGradient(steel, 837f, 903f), Offset(837f, 31f), Size(66f, 78f), CornerRadius(10f))
        rotate(14f, Offset(870f, 737f)) {
            drawRoundRect(Color(0xff111216), Offset(842f, 671f), Size(54f, 84f), CornerRadius(6f))
            drawRoundRect(Color(0xffe4ba74), Offset(846f, 726f), Size(46f, 24f), CornerRadius(4f))
            drawLine(Color(0xffb5b5b1), Offset(894f, 692f), Offset(937f, 692f), 8f)
            drawCircle(Color(0xff8c8a89), 6f, Offset(869f, 692f))
        }
    }
    drawCircle(Brush.linearGradient(steel, Offset(841f, 126f), Offset(899f, 209f)), 44f, pivotPoint)
    drawCircle(Color(0xff28282c), 34f, pivotPoint)
}

// With this pivot and a 22° elbow, the cartridge centre travels from radius
// 334 to 201. The whole 46 × 70 head stays between the label and rim.
internal fun DrawScope.roomArm(progress: Double, light: Color) = translate(910f, 116f) {
    val fraction = if (progress.isFinite()) progress.coerceIn(0.0, 1.0).toFloat() else 0f
    drawCircle(Color(0x66000000), 57f, Offset(2f, 7f))
    drawCircle(Color(0xff1c211d), 55f, Offset.Zero)
    drawCircle(Color(0xff383d36), 50f, Offset.Zero)
    drawCircle(Color(0xff141714), 31f, Offset.Zero)
    rotate(15f + 13.3f * fraction, Offset.Zero) {
        drawRoundRect(Brush.linearGradient(listOf(Color(0xff454b43), Color(0xff292e29)),
            Offset(-26f, -76f), Offset(26f, -6f)), Offset(-26f, -76f), Size(52f, 70f), CornerRadius(10f))
        drawRoundRect(Color(0xff666d61), Offset(-26f, -76f), Size(52f, 70f), CornerRadius(10f), style = Stroke(2f))
        val chrome = Brush.horizontalGradient(steel, -8f, 8f)
        drawLine(Color(0x66000000), Offset(9f, 1f), Offset(9f, 472f), 18f)
        drawLine(chrome, Offset.Zero, Offset(0f, 466f), 16f, StrokeCap.Round)
        translate(0f, 466f) {
            rotate(22f, Offset.Zero) {
                drawLine(Color(0x66000000), Offset(9f, 0f), Offset(9f, 94f), 18f)
                drawLine(chrome, Offset.Zero, Offset(0f, 94f), 16f, StrokeCap.Round)
                drawRoundRect(Color(0x88000000), Offset(-16f, 85f), Size(46f, 70f), CornerRadius(8f))
                drawLine(Color(0xffc6ced0), Offset(19f, 110f), Offset(62f, 99f), 5f, StrokeCap.Round)
                drawRoundRect(Brush.linearGradient(listOf(Color(0xff343a34), Color(0xff161a17)),
                    Offset(-23f, 80f), Offset(23f, 140f)), Offset(-23f, 80f), Size(46f, 70f), CornerRadius(8f))
                drawRoundRect(Color(0xff666d64), Offset(-23f, 80f), Size(46f, 70f), CornerRadius(8f), style = Stroke(2f))
                drawRect(Color(0xffdca070), Offset(-10f, 142f), Size(20f, 9f))
            }
        }
    }
    drawCircle(Color(0xff1c211a), 19f, Offset.Zero)
    drawCircle(light, 16f, Offset.Zero)
}

// Studio 33 is an explicit media choice. The original decks above keep their
// own chassis, label, arm and preview, even when a layout has a walnut finish.
@Composable
internal fun StudioPlatter() {
    val plate = finishBitmap(R.drawable.skin_platter)
    Canvas(Modifier.fillMaxSize()) {
        drawImage(plate, dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Medium)
    }
}

@Composable
internal fun StudioArm(pictureDisc: Boolean, angle: State<Float>) {
    val arm = ImageBitmap.imageResource(R.drawable.skin_arm)
    Canvas(Modifier.fillMaxSize()) {
        scale(size.minDimension / 1000f, pivot = Offset.Zero) {
            if (pictureDisc) grooves(false)
            drawCircle(Color.Black, 17f, spindle)
            drawCircle(Brush.linearGradient(steel, Offset(408f, 504f), Offset(425f, 525f)), 13f, spindle)
            rotate(angle.value, pivotPoint) {
                drawImage(arm, dstOffset = IntOffset(770, 0), dstSize = IntSize(200, 800), filterQuality = FilterQuality.Medium)
            }
        }
    }
}
