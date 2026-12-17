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
    val accent = lime
    Box(modifier.semantics { contentDescription = mode.title }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            scale(size.minDimension / 1000f, pivot = Offset.Zero) { chassis(mode, running, layout, accent) }
        }
        val full = layout?.fullRecord == true
        val diameter = if (full) .738f else .284f
        Cover(account, track, Modifier.fillMaxSize(diameter).graphicsLayer {
            translationX = -size.width * (.082f / diameter)
            translationY = size.height * (.015f / diameter)
            rotationZ = angle.toFloat()
        }.clip(CircleShape), library.downloads)
        Canvas(Modifier.fillMaxSize()) {
            scale(size.minDimension / 1000f, pivot = Offset.Zero) {
                if (full) grooves()
                pickup(RecordSpeed.armAngle(progress).toFloat())
            }
        }
    }
}

@Composable
internal fun SampleTurntable(mode: Visualizer, layout: GridArtwork) {
    val full = layout.fullRecord
    val accent = lime
    Canvas(Modifier.aspectRatio(1f)) {
        scale(size.minDimension / 1000f, pivot = Offset.Zero) {
            chassis(mode, false, layout, accent)
            drawCircle(Brush.linearGradient(listOf(Color(0xff6154ab), Color(0xff152745), Color(0xff499db6))),
                if (full) 369f else 142f, spindle)
            if (full) grooves()
            pickup(RecordSpeed.armAngle(.38).toFloat())
        }
    }
}

private val spindle = Offset(418f, 515f)
private val pivotPoint = Offset(870f, 166f)
private val steel = listOf(Color(0xff454749), Color(0xffc7c8c7), Color.White, Color(0xff797a78), Color(0xff27282a))

private fun DrawScope.grooves() {
    repeat(52) { i ->
        drawCircle(if (i % 11 == 0) Color(0x32000000) else Color(0x13ffffff),
            164f + i * 4, spindle, style = Stroke(if (i % 11 == 0) 4f else 1.4f))
    }
}

private fun DrawScope.chassis(mode: Visualizer, running: Boolean, layout: GridArtwork?, accent: Color) {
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
    drawRect(Brush.linearGradient(finish, Offset.Zero, Offset(420f, 1080f)))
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
    drawCircle(Color(0x68000000), 399f, spindle + Offset(0f, 12f))
    drawCircle(Brush.linearGradient(steel, Offset.Zero, Offset(540f, 920f)), 395f, spindle)
    drawCircle(Color(0xff15151b), 385f, spindle)
    drawCircle(Brush.sweepGradient(listOf(Color(0xff0c0c11), Color(0xff191a20), Color(0xff393941),
        Color(0xff17181d), Color(0xff090a0d), Color(0xff151518), Color(0xff36373b),
        Color(0xff1b1b20), Color(0xff0c0c11)), spindle), 375f, spindle)
    grooves()
    drawCircle(Color(0xff07070a), 156f, spindle)
    drawCircle(Color(0xffd3ba92), 145f, spindle)
    // Recessed speed selector and pilot lamp.
    drawCircle(Color(0x66000000), 54f, Offset(880f, 891f))
    drawCircle(Brush.linearGradient(steel, Offset(834f, 848f), Offset(918f, 912f)), 49f, Offset(880f, 884f))
    drawCircle(Color(0xff252425), 39f, Offset(880f, 884f))
    drawLine(Color.White, Offset(880f, 850f), Offset(880f, 868f), 5f)
    drawCircle(Color(0xff202220), 13f, Offset(784f, 891f))
    drawCircle(if (running) Color(0xffc4f07a) else Color(0xff6f766a), 8f, Offset(784f, 891f))
}

private fun DrawScope.pickup(angle: Float) {
    drawCircle(Color.Black, 17f, spindle)
    drawCircle(Brush.linearGradient(steel, Offset(408f, 504f), Offset(425f, 525f)), 13f, spindle)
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
