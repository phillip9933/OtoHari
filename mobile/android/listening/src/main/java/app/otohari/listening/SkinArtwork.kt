package app.otohari.listening

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.delay
import kotlin.math.*

internal val studioFraming: StudioFraming
    @Composable get() = if (LocalLandscapeDeck.current) StudioFraming.FullDeck else StudioFraming.CloseUp

/** The thumbnail, full editor canvas and live player all use this renderer. Only the
 * live surface subscribes to Media3. Animation reads occur inside graphics layers. */
@Composable
internal fun SkinArtwork(
    skin: PlayerSkin, tile: PlayerTile, modifier: Modifier = Modifier.fillMaxSize(),
    library: LibraryPlayer? = null, active: Boolean = false, progress: Double = .38, occurrence: Long = 0L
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
    val sample = skinSignal(library, running && !reduced &&
        (spectrum || skin.media == "meters" || skin.media == "tape"), spectrum)
    val scale = skin.zoom / 100f
    val frame = studioFraming
    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        when (skin.media) {
            "original" -> {
                val mode = tile.artwork.mode(tile.playerFinish)
                when {
                    mode.turntable -> SampleTurntable(mode, tile.artwork)
                    mode.disc || mode.cassette -> SampleDeck(mode, tile.artwork, Modifier.aspectRatio(1f))
                    else -> cover(Modifier.aspectRatio(1f))
                }
            }
            "realistic" -> BoxWithConstraints(Modifier.aspectRatio(1f).graphicsLayer {
                scaleX = frame.scale
                scaleY = frame.scale
                translationX = size.width * frame.offsetX
                translationY = size.height * frame.offsetY
            }, contentAlignment = Alignment.Center) {
                StudioPlatter()
                val diameter = if (tile.artwork.fullRecord) .738f else .302f
                Box(Modifier.fillMaxSize(diameter).graphicsLayer {
                    translationX = -size.width * .082f / diameter
                    translationY = size.height * .015f / diameter
                    rotationZ = angle.floatValue
                }.clip(CircleShape), contentAlignment = Alignment.Center) {
                    CroppedSkinCover(skin)
                }
                val down = library == null || LocalSkinPlaying.current
                // Reset at the new groove even for repeats or consecutive songs
                // with the same artwork. The canvas and touch target read the
                // same animated angle without recomposing the player per frame.
                val groove = if (LocalFollowArm.current) progress else 0.0
                val armAngle = key(occurrence) {
                    animateFloatAsState(if (down) RecordSpeed.studioAngle(groove).toFloat() else 0f,
                        tween(if (reduced || library == null) 0 else GRID_SAMPLE_MS, easing = LinearEasing),
                        label = "Tonearm")
                }
                StudioArm(tile.artwork.fullRecord, armAngle)
                if (library != null && active && !LocalTelevision.current) {
                    // Match the same 1000-unit source image and pivot that draw the
                    // needle. Moving this hit area with the arm keeps swipes free.
                    val pulse = rememberPlayerPulse(tile)
                    val width = (maxWidth * .16f).coerceAtLeast(44.dp).coerceAtMost(maxWidth * .26f)
                    Box(Modifier.align(Alignment.TopStart)
                        .absoluteOffset(x = maxWidth * .87f - width / 2)
                        .size(width, maxHeight * .8f)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(.5f, .166f / .8f)
                            rotationZ = armAngle.value
                        }.semantics {
                            contentDescription = if (down) "Lift needle and pause" else "Lower needle and play"
                        }.clickable(interactionSource = remember { MutableInteractionSource() },
                            indication = null, role = Role.Button) {
                            pulse()
                            library.toggle()
                        })
                }
            }
            "tape" -> BoxWithConstraints(Modifier.fillMaxSize()) {
                // A brushed chassis around the square deck keeps reels round on
                // unusually tall phones and arbitrarily resized artwork layers.
                SkinTexture("silver")
                BoxWithConstraints(Modifier.aspectRatio(1f).align(Alignment.Center)) {
                    Image(finishPainter(R.drawable.skin_tape), null, Modifier.fillMaxSize())
                    val labelWidth = maxWidth * .746f
                    val radius = maxWidth * .024f
                    Box(Modifier.absoluteOffset(maxWidth * .127f, maxHeight * .209f)
                        .size(labelWidth, maxHeight * .12f).clip(RoundedCornerShape(radius))) {
                        CroppedSkinCover(skin, radius)
                    }
                    for (x in listOf(.312f, .688f)) Image(painterResource(R.drawable.skin_reel), null,
                        Modifier.absoluteOffset(maxWidth * (x - .071f), maxHeight * .339f)
                            .size(maxWidth * .142f).graphicsLayer { rotationZ = angle.floatValue }.clip(CircleShape))
                    Needles(sample, true)
                }
            }
            "meters" -> Column(Modifier.fillMaxSize().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val radius = 12.dp
                Box(Modifier.weight(1f).aspectRatio(1f).border(2.dp, Color(0xffbc9964), RoundedCornerShape(14.dp))
                    .padding(2.dp).clip(RoundedCornerShape(radius))) {
                    CroppedSkinCover(skin, radius)
                }
                Box(Modifier.fillMaxHeight(.27f).aspectRatio(3f)) {
                    VuPanel(sample)
                }
            }
            "cd" -> Box(Modifier.aspectRatio(1f).padding(9.dp).background(Brush.sweepGradient(listOf(
                Color(0xffccc7da), Color(0xff96e6fc), Color(0xffffe5b6), Color.White,
                Color(0xffbcb3ce), Color(0xffb9effc), Color(0xfffec6c0), Color(0xffccc7da))), CircleShape)
                .border(2.dp, Color.DarkGray, CircleShape), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxSize(.88f).graphicsLayer { rotationZ = angle.floatValue }.clip(CircleShape)) {
                    CroppedSkinCover(skin)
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
                    CroppedSkinCover(skin)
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
                    CroppedSkinCover(skin)
                }
            }
            else -> CroppedSkinCover(skin)
        }
    }
}

// Only the designer's main preview reports its actual aperture, after tile
// padding, headings and deck trim. Thumbnails must not replace this measurement.
internal data class CropOpening(val aspect: Float = 1f, val cornerFraction: Float = 0f)
internal val LocalCropOpening = staticCompositionLocalOf<MutableState<CropOpening>?> { null }

/** Use an actual square source, then slide it across the visible window.
 * Cropping before rotation makes the selected patch travel with the label. */
@Composable
private fun CroppedSkinCover(skin: PlayerSkin, radius: Dp = 0.dp) {
    val cover = LocalSkinCover.current
    val opening = LocalCropOpening.current
    val measure = if (opening == null) Modifier else {
        val corner = with(LocalDensity.current) { radius.toPx() }
        Modifier.onSizeChanged {
            if (it.width > 0 && it.height > 0) opening.value = CropOpening(it.width.toFloat() / it.height, corner / it.width)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().then(measure), contentAlignment = Alignment.Center) {
        val side = maxOf(maxWidth, maxHeight)
        val frame = constraints
        CompositionLocalProvider(LocalSleeveArt provides true) {
            cover(Modifier.requiredSize(side).graphicsLayer {
                scaleX = skin.zoom / 100f
                scaleY = scaleX
                translationX = (.5f - skin.focusX / 100f) * (size.width * scaleX - frame.maxWidth)
                translationY = (.5f - skin.focusY / 100f) * (size.height * scaleY - frame.maxHeight)
            })
        }
    }
}

@Composable
internal fun StereoVu(library: LibraryPlayer? = null, active: Boolean = false) {
    val reduced = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor == 0f ||
        LocalInterface.current.motion == ScreenMotion.Off
    val running = active && !reduced && library != null && isRendering(library.player)
    val levels = skinSignal(library, running, spectrum = false)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(3f)) { VuPanel(levels, PlayerField.Vu.title) }
    }
}

@Composable
private fun VuPanel(levels: State<DoubleArray?>, description: String? = null) {
    Image(finishPainter(R.drawable.skin_vu), description, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
    Needles(levels, false)
}

@Composable
private fun skinSignal(library: LibraryPlayer?, active: Boolean, spectrum: Boolean): State<DoubleArray?> {
    val sample = remember(library, active, spectrum) {
        mutableStateOf(if (library == null) doubleArrayOf(.57, .72, .36, .92, .32, .59, .41, .15) else null)
    }
    if (active && library != null) {
        LaunchedEffect(library, spectrum) {
            try {
                while (true) {
                    val input = if (spectrum) library.visualSample(true) else library.stereoSample()
                    sample.value = if (spectrum) input?.takeIf { it.size == 8 && it.all(Double::isFinite) }
                        else vuFrame(sample.value, input)
                    delay(if (input == null) 125 else if (spectrum) 50 else 42)
                }
            } finally {
                if (spectrum) library.stopVisuals()
            }
        }
    }
    return sample
}

// The engraved zero mark is about 80% of the sweep. A 0.2 RMS input
// reaches that mark. At 24 Hz the needle settles in ~300 ms, then falls slowly.
internal fun vuFrame(previous: DoubleArray?, input: DoubleArray?): DoubleArray? {
    if (input == null || input.size != 2 || !input.all(Double::isFinite)) return null
    return DoubleArray(2) { i ->
        val target = (input[i] * 4).coerceIn(0.0, 1.0)
        val last = previous?.getOrNull(i) ?: 0.0
        last + (target - last) * if (target > last) .42 else .18
    }
}

@Composable
private fun Needles(levels: State<DoubleArray?>, tape: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        for (channel in 0..1) {
            val level = levels.value?.get(channel)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            val x = size.width * if (channel == 0) .267f else .733f
            val origin = Offset(x, size.height * if (tape) .938f else .79f)
            val swing = level * 2 - 1
            val tip = Offset(x + swing * .136f * size.width,
                size.height * if (tape) .82f else .375f + .107f * swing * swing)
            drawLine(Color(0xffa23511), origin, tip, size.width * .004f, StrokeCap.Round)
            drawCircle(Color(0xff4b392b), size.width * .007f, origin)
        }
    }
}
