package app.otohari.listening

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.delay
import kotlin.math.*

/** The thumbnail, full editor canvas and live player all use this renderer. Only the
 * live surface subscribes to Media3. Animation reads occur inside graphics layers. */
@Composable
internal fun SkinArtwork(
    skin: PlayerSkin, tile: PlayerTile, modifier: Modifier = Modifier.fillMaxSize(),
    library: LibraryPlayer? = null, active: Boolean = false, progress: Float = .38f
) {
    val running = active && library != null && isRendering(library.player)
    val cover = LocalSkinCover.current
    val speed = if (library != null) tile.artwork.effectiveSpeed(library.preferences.recordSpeed.collectAsState().value)
        else RecordSpeed.normal
    val angle = remember(skin.media) { mutableFloatStateOf(0f) }
    val reduced = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor == 0f ||
        LocalInterface.current.motion == ScreenMotion.Off
    val moving = running && skin.spin && !reduced
    if (moving && (skin.media == "tape" || (speed.rpm != 0.0 && skin.media in listOf("cd", "realistic")))) {
        LaunchedEffect(skin.media, speed) {
            var previous = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    val dt = (now - previous) / 1e9
                    angle.floatValue = if (skin.media == "tape") ((angle.floatValue + dt * 95) % 360).toFloat()
                        else speed.advance(angle.floatValue.toDouble(), dt).toFloat()
                    previous = now
                }
            }
        }
    }
    val spectrum = skin.media in listOf("spectrum", "desktop")
    val sample = remember(spectrum, library) {
        mutableStateOf(if (library == null) doubleArrayOf(.62, .76, .54, .79, .41, .24, .48, .19) else null)
    }
    if (running && !reduced && (spectrum || skin.media == "meters" || skin.media == "tape")) {
        LaunchedEffect(library, spectrum) {
            try {
                while (true) {
                    val levels = library.visualSample(spectrum)
                    sample.value = levels?.takeIf { it.size == (if (spectrum) 8 else 2) && it.all { v -> v.isFinite() } }
                    delay(if (levels == null) 160 else 50)
                }
            } finally {
                sample.value = null
                library.stopVisuals()
            }
        }
    }
    val scale = skin.zoom / 100f
    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        when (skin.media) {
            "realistic" -> Box(Modifier.aspectRatio(1f).graphicsLayer {
                scaleX = 1.19f
                scaleY = scaleX
                translationX = -size.width * .08f
                translationY = -size.height * .04f
            }, contentAlignment = Alignment.Center) {
                val layout = tile.artwork.copy(deckDesign = "classic", armDesign = null)
                TurntableBase(Visualizer.Walnut, running, layout, true)
                val diameter = if (layout.fullRecord) .738f else .302f
                Box(Modifier.fillMaxSize(diameter).graphicsLayer {
                    translationX = -size.width * .082f / diameter
                    translationY = size.height * .015f / diameter
                    rotationZ = angle.floatValue
                }.clip(CircleShape), contentAlignment = Alignment.Center) {
                    cover(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale })
                }
                TurntableArm(layout, progress.toDouble(), true)
            }
            "tape" -> BoxWithConstraints(Modifier.fillMaxSize()) {
                // A brushed chassis around the square deck keeps reels round on
                // unusually tall phones and arbitrarily resized artwork layers.
                SkinTexture("silver")
                BoxWithConstraints(Modifier.aspectRatio(1f).align(Alignment.Center)) {
                    Image(painterResource(R.drawable.skin_tape), null, Modifier.fillMaxSize())
                    val labelWidth = maxWidth * .746f
                    Box(Modifier.absoluteOffset(maxWidth * .127f, maxHeight * .209f)
                        .size(labelWidth, maxHeight * .12f).clip(RoundedCornerShape(maxWidth * .024f))) {
                        cover(Modifier.requiredSize(labelWidth).graphicsLayer {
                            scaleX = scale; scaleY = scale
                            translationY = size.height * .13f * scale
                        })
                    }
                    for (x in listOf(.312f, .688f)) Image(painterResource(R.drawable.skin_reel), null,
                        Modifier.absoluteOffset(maxWidth * (x - .071f), maxHeight * .339f)
                            .size(maxWidth * .142f).graphicsLayer { rotationZ = angle.floatValue }.clip(CircleShape))
                    Needles(sample, true)
                }
            }
            "meters" -> Column(Modifier.fillMaxSize().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.weight(1f).aspectRatio(1f).border(2.dp, Color(0xffbc9964), RoundedCornerShape(14.dp))
                    .padding(2.dp).clip(RoundedCornerShape(12.dp))) {
                    cover(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale })
                }
                Box(Modifier.fillMaxHeight(.27f).aspectRatio(3f)) {
                    Image(painterResource(R.drawable.skin_vu), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    Needles(sample, false)
                }
            }
            "cd" -> Box(Modifier.aspectRatio(1f).padding(9.dp).background(Brush.sweepGradient(listOf(
                Color(0xffccc7da), Color(0xff96e6fc), Color(0xffffe5b6), Color.White,
                Color(0xffbcb3ce), Color(0xffb9effc), Color(0xfffec6c0), Color(0xffccc7da))), CircleShape)
                .border(2.dp, Color.DarkGray, CircleShape), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxSize(.88f).graphicsLayer { rotationZ = angle.floatValue }.clip(CircleShape)) {
                    cover(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale })
                }
                Spacer(Modifier.fillMaxSize(.23f).background(Color(0xff363533), CircleShape).border(7.dp, Color.LightGray, CircleShape))
            }
            "spectrum", "desktop" -> {
                val desktop = skin.media == "desktop"
                if (desktop) Box(Modifier.fillMaxSize().padding(8.dp).background(Color(0xff060f0d))
                    .border(6.dp, Color(0xff82878e)))
                else cover(Modifier.fillMaxSize().graphicsLayer { alpha = .35f; scaleX = scale; scaleY = scale })
                Box(Modifier.fillMaxSize(.62f).align(Alignment.TopCenter).padding(top = 14.dp).aspectRatio(1f)
                    .clip(RoundedCornerShape(14.dp))) {
                    cover(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale })
                }
                Canvas(Modifier.fillMaxWidth(.84f).fillMaxHeight(.27f).align(Alignment.BottomCenter).padding(bottom = 22.dp)) {
                    val bands = sample.value
                    val dx = size.width / 32
                    for (i in 0..31) {
                        val amp = bands?.get(i/4)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                        val top = size.height - (size.height * amp).coerceAtLeast(2f)
                        drawLine(if (desktop) Color(0xff8eeb59) else Color(0xfffcc87a),
                            Offset(dx * i, size.height), Offset(dx * i, top), dx * .7f)
                    }
                }
            }
            "glass" -> {
                cover(Modifier.fillMaxSize().graphicsLayer { scaleX = 1.4f; scaleY = scaleX; alpha = .28f })
                Box(Modifier.aspectRatio(1f).padding(25.dp).border(2.dp, Color(0x99ffffff), RoundedCornerShape(22.dp))
                    .background(Color(0x40ffffff), RoundedCornerShape(22.dp)).padding(12.dp).clip(RoundedCornerShape(14.dp))) {
                    cover(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale })
                }
            }
            else -> cover(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale })
        }
    }
}

@Composable
private fun Needles(levels: State<DoubleArray?>, tape: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        for (channel in 0..1) {
            val level = levels.value?.get(channel)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            val x = size.width * if (channel == 0) .267f else .733f
            val origin = Offset(x, size.height * if (tape) .938f else .85f)
            val tip = Offset(x + (level * .272f - .136f) * size.width, size.height * if (tape) .82f else .49f)
            drawLine(Color(0xffa23511), origin, tip, size.width * .004f, StrokeCap.Round)
            drawCircle(Color(0xff4b392b), size.width * .007f, origin)
        }
    }
}
