package app.otohari.listening

import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.text.format.DateFormat
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun AmbientControls(tile: PlayerTile, change: (PlayerTile) -> Unit) {
    if (tile.field == PlayerField.Fireplace) {
        Heading("Christmas decorations")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in Decorations.entries) Key(mode.name, mode == (tile.decorations ?: Decorations.December)) {
                change(tile.copy(decorations = mode))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("Motion", tile.still != true) { change(tile.copy(still = false)) }
            Key("Still image", tile.still == true) { change(tile.copy(still = true)) }
            if (tile.still != true) Key("Fire sounds with music", tile.crackle == true) {
                change(tile.copy(crackle = tile.crackle != true))
            }
        }
        AmbientVideoDownloads()
    }
    if (tile.field == PlayerField.Clock) {
        val current = tile.clockFace ?: ClockFace.Modern
        Heading("Clock face")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (face in ClockFace.entries) Key(face.name, current == face) { change(tile.copy(clockFace = face)) }
        }
        Heading(if (current.analog) "Hands" else "Time format")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (current.analog) {
                for (hands in ClockHands.entries) Key(hands.name, (tile.hands ?: ClockHands.Baton) == hands) {
                    change(tile.copy(hands = hands))
                }
            } else {
                for (format in ClockFormat.entries) {
                    val title = when (format) {
                        ClockFormat.System -> "System"
                        ClockFormat.Twelve -> "12 hour"
                        ClockFormat.TwentyFour -> "24 hour"
                    }
                    Key(title, (tile.clockFormat ?: ClockFormat.System) == format) { change(tile.copy(clockFormat = format)) }
                }
            }
            Key("Seconds", tile.seconds == true) { change(tile.copy(seconds = tile.seconds != true)) }
        }
    }
}

// Align updates with the local minute boundary, including a month or time zone change.
@Composable
private fun wallTime(active: Boolean, seconds: Boolean = false): Calendar {
    val tick = if (seconds) 1000L else 60000L
    val now by produceState(Calendar.getInstance(), active, tick) {
        while (active) {
            value = Calendar.getInstance()
            delay(tick - System.currentTimeMillis() % tick)
        }
    }
    return now
}

@Composable
internal fun AmbientVideoDownloads() {
    val store = AmbientMediaStore.get(LocalContext.current)
    val states by store.states.collectAsState()
    Heading("Motion video downloads")
    Text(
        "The player uses the smoothest version you’ve downloaded. Still images always work offline.",
        color = muted,
        style = MaterialTheme.typography.bodySmall,
    )
    val television = LocalTelevision.current
    for (scene in AmbientScene.entries) {
        val state = states[scene] ?: AmbientDownloadState.NotDownloaded
        val sizeText = storageSize(scene.expectedBytes)
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${scene.title} · $sizeText", Modifier.weight(1f), color = lettering)
                if (television) {
                    when (state) {
                        is AmbientDownloadState.NotDownloaded -> Key("Download") { store.download(scene) }
                        is AmbientDownloadState.Downloading -> Key("Cancel") { store.cancel(scene) }
                        is AmbientDownloadState.Downloaded -> Key("Remove") { store.remove(scene) }
                        is AmbientDownloadState.Failed -> Key("Retry") { store.download(scene) }
                    }
                } else {
                    when (state) {
                        is AmbientDownloadState.NotDownloaded -> SecondaryButton(
                            onClick = { store.download(scene) },
                            modifier = Modifier.semantics { contentDescription = "Download ${scene.title}" },
                        ) { Text("Download") }
                        is AmbientDownloadState.Downloading -> TextButton(
                            onClick = { store.cancel(scene) },
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "Cancel ${scene.title} download" },
                        ) { Text("Cancel") }
                        is AmbientDownloadState.Downloaded -> TextButton(
                            onClick = { store.remove(scene) },
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = "Remove ${scene.title} video" },
                        ) { Text("Remove") }
                        is AmbientDownloadState.Failed -> SecondaryButton(
                            onClick = { store.download(scene) },
                            modifier = Modifier.semantics { contentDescription = "Retry ${scene.title} download" },
                        ) { Text("Retry") }
                    }
                }
            }
            when (state) {
                is AmbientDownloadState.Downloading -> {
                    LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "${storageSize(state.bytes)} of $sizeText · ${(state.fraction * 100).toInt()}%",
                        color = muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                is AmbientDownloadState.Downloaded -> Text("Downloaded", color = muted, style = MaterialTheme.typography.bodySmall)
                is AmbientDownloadState.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                is AmbientDownloadState.NotDownloaded -> Unit
            }
        }
    }
}

@Composable
internal fun fireplaceVolume(tile: PlayerTile, library: LibraryPlayer): Float {
    if (tile.crackle != true || tile.still == true) return 0f
    val volume by library.preferences.volume.collectAsState()
    val output = library.speakers?.state?.collectAsState()?.value
    return tile.fireplaceVolume(isRendering(library.player), volume.takeIf { output?.destination == null })
}

@Composable
internal fun Fireplace(tile: PlayerTile, active: Boolean, volume: Float = 0f, immersive: Boolean = false) {
    val context = LocalContext.current
    val store = remember(context) { AmbientMediaStore.get(context) }
    val states by store.states.collectAsState()
    val month = wallTime(active).get(Calendar.MONTH) + 1
    val festive = (tile.decorations ?: Decorations.December).visible(month)
    val scene = AmbientScene.forFireplace(festive) { states[it] == AmbientDownloadState.Downloaded }
    val poster = if (festive) R.drawable.oh_winter_poster else R.drawable.oh_hearth_room_poster
    val localVideo = remember(scene, states[scene]) { store.verifiedFile(scene) }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(Color(0xff170c07)), contentAlignment = Alignment.Center) {
        // Center crop the poster and video identically, including on tall screens.
        val width = maxOf(maxWidth, maxHeight * (16f / 9))
        val frame = Modifier.requiredSize(width, width * (9f / 16))
        Image(painterResource(poster), null, frame, contentScale = ContentScale.FillBounds)
        if (active && tile.still != true && localVideo != null) key(localVideo.absolutePath, immersive) {
            FireLoop(localVideo, scene.playbackRate, volume, frame, direct = immersive && scene.smooth)
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color(0x44000000), .17f to Color.Transparent, .24f to Color(0x66000000),
            .35f to Color(0x66000000), .43f to Color.Transparent, .83f to Color.Transparent, 1f to Color(0x53000000))))
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun FireLoop(file: File, rate: Float, volume: Float, modifier: Modifier, direct: Boolean) {
    val context = LocalContext.current
    // This player owns no media session or audio focus. Its lifetime is the visible canvas.
    var failed by remember(file.absolutePath) { mutableStateOf(false) }
    if (failed) return
    val player = remember(context, file.absolutePath, rate) {
        ExoPlayer.Builder(context).build().apply {
            this.volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            setPlaybackSpeed(rate)
            addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) { failed = true }
            })
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        }
    }
    DisposableEffect(player) {
        player.prepare()
        player.playWhenReady = true
        onDispose { player.release() }
    }
    SideEffect { player.volume = volume }
    if (direct) {
        // Use the video compositor for full-screen motion. Keep the buffer at the
        // encoded size even when center-cropping a landscape clip in portrait.
        AndroidView(factory = { SurfaceView(it).apply { holder.setFixedSize(1600, 900) } },
            modifier = modifier, update = { player.setVideoSurfaceView(it) })
    } else {
        // Smaller custom tiles need the canvas's clipping and transforms.
        AndroidView(factory = { TextureView(it).apply { isOpaque = false } }, modifier = modifier,
            update = { player.setVideoTextureView(it) })
    }
}

@Composable
internal fun PlayerClock(tile: PlayerTile, active: Boolean) {
    val seconds = tile.seconds == true
    val time = wallTime(active, seconds)
    val face = tile.clockFace ?: ClockFace.Modern
    val use24 = when (tile.clockFormat) {
        ClockFormat.Twelve -> false
        ClockFormat.TwentyFour -> true
        else -> DateFormat.is24HourFormat(LocalContext.current)
    }
    val pattern = (if (use24) "HH:mm" else "h:mm") + (if (seconds) ":ss" else "") + (if (use24) "" else " a")
    val label = remember(pattern, time) { SimpleDateFormat(pattern, Locale.getDefault()).format(time.time) }
    val cream = Color(0xfffff1d6)
    Canvas(Modifier.fillMaxSize().semantics { contentDescription = label }) {
        if (size.minDimension <= 0) return@Canvas
        if (!face.analog) {
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = when (face) {
                    ClockFace.Serif -> Typeface.SERIF
                    ClockFace.Mono -> Typeface.MONOSPACE
                    else -> Typeface.DEFAULT
                }
                color = cream.toArgb()
                textAlign = Paint.Align.CENTER
                textSize = size.height * .83f
                textSize *= minOf(1f, size.width * .96f / measureText(label))
                setShadowLayer(textSize * .12f, 0f, 2f, android.graphics.Color.BLACK)
            }
            drawContext.canvas.nativeCanvas.drawText(label, center.x, center.y - (pen.ascent() + pen.descent()) / 2, pen)
            return@Canvas
        }
        val r = size.minDimension * .49f
        val ink = if (face == ClockFace.Midnight) cream else Color(0xff241a14)
        val brass = Color(0xffc49955)
        drawCircle(brass, r)
        drawCircle(when (face) {
            ClockFace.Midnight -> Color(0xff101926)
            ClockFace.Railway -> Color.White
            else -> cream
        }, r * .96f)
        repeat(60) { i ->
            val hour = i % 5 == 0
            rotate(i * 6f) {
                drawLine(ink, center - Offset(0f, r * .89f), center - Offset(0f, r * (if (hour) .71f else .83f)),
                    r * (if (hour) .045f else .011f))
            }
        }
        fun hand(angle: Float, length: Float, width: Float) = rotate(angle) {
            val end = center - Offset(0f, r * length)
            when (tile.hands ?: ClockHands.Baton) {
                ClockHands.Needle -> drawLine(ink, center, end, r * .022f)
                ClockHands.Baton -> drawLine(ink, center, end, r * width, StrokeCap.Round)
                ClockHands.Sword -> drawPath(Path().apply {
                    moveTo(end.x, end.y)
                    lineTo(center.x + r * width, center.y - r * .2f)
                    lineTo(center.x, center.y + r * .08f)
                    lineTo(center.x - r * width, center.y - r * .2f)
                    close()
                }, ink)
            }
        }
        val second = if (seconds) time.get(Calendar.SECOND) else 0
        val minute = time.get(Calendar.MINUTE) + second / 60f
        hand(time.get(Calendar.HOUR) * 30 + minute / 2, .49f, .085f)
        hand(minute * 6, .75f, .055f)
        if (seconds) rotate(second * 6f) {
            val red = Color(0xffdb4f39)
            drawLine(red, center + Offset(0f, r * .18f), center - Offset(0f, r * .86f), r * .02f)
            if (face == ClockFace.Railway) drawCircle(red, r * .08f, center - Offset(0f, r * .64f))
        }
        drawCircle(brass, r * .063f)
    }
}
