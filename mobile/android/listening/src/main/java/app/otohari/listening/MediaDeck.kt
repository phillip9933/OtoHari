package app.otohari.listening

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.RadioStatus

// Only a live, usable faceplate can take over the grid's fallback transport.
internal class DeckTarget(val focus: FocusRequester) {
    var attached by mutableStateOf(false)
}

internal val LocalDeckTarget = staticCompositionLocalOf<DeckTarget?> { null }
internal val LocalDeckKeys = staticCompositionLocalOf { true }

// The cassette and CD plates have key wells baked in starting at y=825/1000.
// Crop before rotation, keeping the reels and disc aligned when a layout supplies its own transport.
private val DeckWithoutKeys = GenericShape { size, _ ->
    addRoundRect(androidx.compose.ui.geometry.RoundRect(
        androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height * .82f),
        androidx.compose.ui.geometry.CornerRadius(size.width * .055f)))
}

@Composable
internal fun MediaDeck(account: DroppedNeedle.Session, library: LibraryPlayer, track: Track, mode: Visualizer,
                       modifier: Modifier, running: Boolean, progress: Double, interactive: Boolean, layout: GridArtwork?) {
    val spin by library.preferences.spinCD.collectAsState()
    val tape = remember(mode, progress) { if (mode.cassette) TapeWind(progress) else null }
    val winding by rememberUpdatedState(tape)
    val motion = remember(mode, track.id) { mutableStateOf(DeckMotion()) }
    val moving = running && (mode.cassette || (layout?.spin ?: spin))
    LaunchedEffect(moving, motion) {
        if (!moving || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            if (now - last >= 30_000_000) {
                motion.value = motion.value.advance((now - last) / 1e9, winding)
                last = now
            }
        }
    }
    val player = library.player
    val reconnecting by library.reconnecting.collectAsState()
    val radio by library.radioStatus.collectAsState()
    val toggle = when {
        library.playbackFailed && !reconnecting -> Transport.Retry
        radio == RadioStatus.Finding -> Transport.Stop
        player.playWhenReady && player.playbackState != Player.STATE_ENDED -> Transport.Pause
        else -> Transport.Play
    }
    val pulse = rememberPlayerPulse(if (layout != null) LocalDeckArtwork.current else null, app.otohari.core.DeckKeyStyle.Deck)
    DeckFace(mode, layout, modifier, track.title, track.artist, tape, motion, toggle, interactive,
        LocalPhoneMotion.current == null || canSkipForward(library), { index ->
        pulse()
        when (index) {
            0 -> library.previous()
            2 -> library.next()
            else -> library.toggle()
        }
    }) { Cover(account, track, it, library.downloads) }
}

@Composable
internal fun SampleDeck(mode: Visualizer, layout: GridArtwork, modifier: Modifier) {
    val sample = LocalCaptionSample.current
    DeckFace(mode, layout, modifier, sample.title, sample.artist, if (mode.cassette) TapeWind(.38) else null,
        remember { mutableStateOf(DeckMotion()) }, Transport.Play, false, true, {}) {
        Image(finishPainter(R.drawable.skin_sample), null, it, contentScale = ContentScale.Crop)
    }
}

@Composable
private fun DeckFace(mode: Visualizer, layout: GridArtwork?, modifier: Modifier, title: String, artist: String,
                     tape: TapeWind?, motion: State<DeckMotion>, toggle: Transport, interactive: Boolean,
                     canAdvance: Boolean, actionAt: (Int) -> Unit, cover: @Composable (Modifier) -> Unit) {
    val plate = when (mode) {
        Visualizer.ClearCD -> R.drawable.cd_clear
        Visualizer.PortableCD -> R.drawable.cd_portable
        Visualizer.Portable -> R.drawable.tape_portable
        Visualizer.Deck -> R.drawable.tape_deck
        else -> R.drawable.tape_original
    }
    val vertical = mode.cassette && (layout?.vertical ?: (mode == Visualizer.Portable))
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth, maxHeight)
        val enabled = interactive && side >= 208.dp
        val target = LocalDeckTarget.current
        val showKeys = LocalDeckKeys.current
        if (showKeys && enabled && target != null) DisposableEffect(target) {
            target.attached = true
            onDispose { target.attached = false }
        }
        val face = Modifier.size(side).rotate(if (vertical) -90f else 0f)
        Box(if (showKeys) face else face.shadow(side * .022f, DeckWithoutKeys, clip = true), contentAlignment = Alignment.Center) {
            if (mode.disc) {
                val disc = Modifier.size(side * .71f).absoluteOffset(y = side * -.057f)
                    .graphicsLayer { rotationZ = motion.value.first.toFloat() }.clip(CircleShape)
                if (layout?.trackLabel == true) DiscPrint(title, artist, side * .71f, disc)
                else cover(disc)
            }
            Image(finishPainter(plate), null, Modifier.fillMaxSize())
            // Tint the chassis only. The window, printed label, keycaps and
            // moving parts keep their original contrast with every finish.
            val tint = layout?.tint ?: if (layout?.finish == "theme") lime.toArgb() else null
            if (tint != null || layout?.deckColor != null) {
                val stencil = when (mode) {
                    Visualizer.ClearCD -> R.drawable.cd_clear_housing
                    Visualizer.PortableCD -> R.drawable.cd_portable_housing
                    Visualizer.Portable -> R.drawable.tape_portable_housing
                    Visualizer.Deck -> R.drawable.tape_deck_housing
                    else -> R.drawable.tape_original_housing
                }
                val custom = layout?.deckColor?.drop(1)?.toIntOrNull(16)
                val paint = custom ?: tint
                if (paint != null) DeckPaint(stencil, paint, mode == Visualizer.Portable || mode == Visualizer.PortableCD,
                    opacity = if (custom != null) 1f else .4f)
            }
            if (tape != null) {
                layout?.tapeColor?.drop(1)?.toIntOrNull(16)?.let { DeckPaint(R.drawable.tape_shell, it, false) }
                val thumbnail = Modifier.size(side * .12f).absoluteOffset(-side * .318f, -side * .264f)
                    .clearAndSetSemantics {}
                if (layout?.trackLabel == true) {
                    Box(thumbnail.background(Color(0xff221f1e)), contentAlignment = Alignment.Center) {
                        val font = with(LocalDensity.current) { (side * .082f).toSp() }
                        Text("A", fontSize = font, lineHeight = font, color = Color(0xfffff4d7), fontWeight = FontWeight.Black)
                    }
                } else cover(thumbnail)
                TapeLabel(title, artist, side)
                val hub = ImageBitmap.imageResource(R.drawable.tape_hub)
                val pack = ImageBitmap.imageResource(R.drawable.tape_wind)
                Canvas(Modifier.fillMaxSize()) {
                    val phase = motion.value
                    scale(size.minDimension / 1000, pivot = Offset.Zero) {
                        reel(hub, pack, Offset(293f, 459f), tape.supply, phase.first)
                        reel(hub, pack, Offset(707f, 459f), tape.takeup, phase.second)
                    }
                }
            } else if (enabled) {
                Box(Modifier.size(side * .54f).absoluteOffset(y = side * -.026f).clip(CircleShape)
                    .focusProperties { canFocus = false }.deckAction(toggle) { actionAt(1) })
            }
        }
        if (showKeys) listOf(Transport.Previous, toggle, Transport.Next).forEachIndexed { index, icon ->
            val offset = side * (.23f * (index - 1))
            val width = side * .21f
            val height = (side * .15f).coerceAtLeast(44.dp)
            val placement = if (vertical) Modifier.absoluteOffset(side * .393f, offset).size(height, width)
                else Modifier.absoluteOffset(offset, side * .393f).size(width, height)
            val key = if (index == 1 && target != null) Modifier.focusRequester(target.focus) else Modifier
            val available = index != 2 || canAdvance
            val action = if (!enabled) Modifier else key.deckAction(icon, available) { actionAt(index) }
            Box(placement.then(action).graphicsLayer { alpha = if (available) 1f else .45f }, contentAlignment = Alignment.Center) {
                TransportGlyph(icon, if (index == 1) Color(0xff311509) else Color(0xfffdf6e7),
                    Modifier.size(side * .086f), primary = index == 1)
            }
        }
    }
}

// The stencil excludes the keys, label and opening. Isolate SrcIn from the moving disc.
@Composable
private fun DeckPaint(stencil: Int, number: Int, lightPrint: Boolean, opacity: Float = 1f) {
    val paint = Color(0xff000000.toInt() or number)
    val top = if (lightPrint) Color.Black else Color.White
    Image(painterResource(stencil), null, Modifier.fillMaxSize()
        .graphicsLayer { alpha = opacity; compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val sheen = Brush.verticalGradient(0f to lerp(paint, top, .48f), .11f to lerp(paint, top, .43f),
                .24f to paint, .68f to lerp(paint, Color.Black, .28f), .82f to lerp(paint, Color.White, .12f),
                1f to lerp(paint, Color.Black, .32f))
            onDrawWithContent {
                drawContent()
                drawRect(sheen, blendMode = BlendMode.SrcIn)
            }
        })
}

@Composable
private fun Modifier.deckAction(icon: Transport, enabled: Boolean = true, action: () -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    val language = LocalLanguage.current.active
    val label = when (icon) {
        Transport.Stop -> language[InterfaceLabel.StopAutoplay]
        Transport.Previous -> language[InterfaceLabel.Previous]
        Transport.Next -> language[InterfaceLabel.Next]
        Transport.Pause -> language[InterfaceLabel.Pause]
        Transport.Play -> language[InterfaceLabel.Play]
        Transport.Retry -> language[InterfaceLabel.Retry]
        else -> icon.name
    }
    val shape = RoundedCornerShape(22)
    return this.onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(3.dp, lime, shape) else Modifier)
        .semantics { contentDescription = label }
        .clip(shape).clickable(enabled = enabled, role = Role.Button, onClick = action)
}

@Composable
private fun DiscPrint(title: String, artist: String, diameter: Dp, modifier: Modifier) {
    val ink = Color(0xff232632)
    val density = LocalDensity.current
    val silver = listOf(Color(0xffb7bdcf), Color(0xfff9f6e9), Color(0xffd8ebe8), Color(0xfff2e8ee), Color(0xffadb7cb))
    Box(modifier.background(Brush.linearGradient(silver)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val d = size.minDimension
            for (r in listOf(.16f, .174f, .451f, .464f)) {
                drawCircle(ink.copy(alpha = .55f), d * r, style = Stroke(d * .002f))
            }
        }
        val small = with(density) { (diameter * .042f).toSp() }
        val large = with(density) { (diameter * .06f).toSp() }
        Text("S T E R E O", Modifier.absoluteOffset(y = diameter * -.244f), color = ink, fontWeight = FontWeight.Bold,
            fontSize = small, lineHeight = small * 1.1)
        Column(Modifier.width(diameter * .6f).absoluteOffset(y = diameter * .248f),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, fontSize = large, lineHeight = large * 1.2, color = ink, fontWeight = FontWeight.Bold,
                overflow = TextOverflow.Ellipsis, maxLines = 1)
            Text(artist, fontSize = small, lineHeight = small * 1.2, color = ink,
                overflow = TextOverflow.Ellipsis, maxLines = 1)
        }
    }
}

@Composable
private fun TapeLabel(title: String, artist: String, side: Dp) {
    val density = LocalDensity.current
    Column(Modifier.width(side * .508f).absoluteOffset(side * .021f, -side * .267f).clearAndSetSemantics {}) {
        // Scale the printed label with the cassette. The standard title remains accessible below.
        val titleSize = with(density) { (side * .046f).toSp() }
        val artistSize = with(density) { (side * .038f).toSp() }
        Text(title, maxLines = 1, fontSize = titleSize, lineHeight = titleSize * 1.35,
            overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, color = Color(0xff231e1a))
        Text(artist, maxLines = 1, fontSize = artistSize, lineHeight = artistSize * 1.45,
            overflow = TextOverflow.Ellipsis, color = Color(0xff433d35))
    }
}

// The tape pack changes radius, but the studio lighting is stationary.
// Only the moulded cap turns. Read rotation in draw so the faceplate stays cached.
private fun DrawScope.reel(hub: ImageBitmap, pack: ImageBitmap, center: Offset, radius: Double, angle: Double) {
    fun DrawScope.part(bitmap: ImageBitmap, r: Float) {
        scale(2f * r / bitmap.width, pivot = center) {
            drawImage(bitmap, center - Offset(bitmap.width / 2f, bitmap.height / 2f))
        }
    }
    part(pack, radius.toFloat())
    rotate(angle.toFloat(), center) { part(hub, 65f) }
}
