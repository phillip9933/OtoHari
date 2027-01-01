package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.input.key.Key as RemoteKey
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

@Stable
internal class LyricPanel(val mode: LyricsMode, val television: Boolean) {
    var open by mutableStateOf(false)
        private set
    private var fits = false
    fun measure(width: Int, height: Int) {
        fits = mode.fits(width, height, television)
        if (!fits) open = false
    }
    fun toggle(fullScreen: () -> Unit) {
        if (fits) open = !open else fullScreen()
    }
    fun close() { open = false }
}

@Composable
internal fun ArtworkOrLyrics(panel: LyricPanel?, modifier: Modifier, session: DroppedNeedle.Session,
                             library: LibraryPlayer, track: Track, fullScreen: () -> Unit,
                             artwork: @Composable (Modifier) -> Unit) {
    if (panel == null) {
        artwork(modifier)
        return
    }
    val density = LocalDensity.current.density
    key(panel, density) {
        Box(modifier.onSizeChanged {
            panel.measure((it.width / density).toInt(), (it.height / density).toInt())
        }, contentAlignment = Alignment.Center) {
            if (panel.open) {
                BackHandler { panel.close() }
                Column(Modifier.fillMaxSize()) {
                    key(track.id) {
                        Lyrics(session, track, library, panel.television, expand = fullScreen, close = panel::close)
                    }
                }
            } else artwork(Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun ColumnScope.Lyrics(session: DroppedNeedle.Session, track: Track, library: LibraryPlayer,
                                television: Boolean, expand: (() -> Unit)? = null, close: () -> Unit) {
    val inline = expand != null
    val language = LocalLanguage.current.active
    val occurrence by library.occurrence.collectAsState()
    val player = library.player
    val reconnecting by library.reconnecting.collectAsState()
    val offline by library.preferences.offlineOnly.collectAsState()
    var retry by remember(track.id) { mutableIntStateOf(0) }
    var reading by remember(track.id) { mutableStateOf(true) }
    var lines by remember(track.id) { mutableStateOf(emptyList<LyricRow>()) }
    var message by remember(track.id, retry) { mutableStateOf<InterfaceLabel?>(null) }
    var follow by remember(track.id, occurrence) { mutableStateOf(true) }
    var active by remember(track.id) { mutableIntStateOf(-1) }
    var word by remember(track.id) { mutableIntStateOf(-1) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var duration by remember { mutableLongStateOf(0L) }
    var seekable by remember { mutableStateOf(false) }
    val motion = LocalInterface.current.motion
    var positionMs by remember(track.id) { mutableLongStateOf(-1L) }
    var reducedMotion by remember { mutableStateOf(motion == ScreenMotion.Off) }
    val timeline = remember(lines) { LyricTimeline(lines) }
    val timed = timeline.timed
    val screenButton = remember { FocusRequester() }
    LaunchedEffect(television, inline) {
        if (television && !inline) {
            withFrameNanos { }
            screenButton.requestFocus()
        }
    }
    var requested by remember(track.id, occurrence) { mutableStateOf<Int?>(null) }
    fun resumeFollowing() {
        follow = true
        requested = null
        if (television && timed) screenButton.requestFocus()
    }
    // Keep focus on the toolbar during playback. Only a deliberate Down
    // moves focus into timed lines, anchored to the current position.
    val toolbar = Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
        if (television && timed && follow && event.type == KeyEventType.KeyDown && event.key == RemoteKey.DirectionDown) {
            requested = timeline.browseIndex(player.currentPosition)
            follow = false
            true
        } else false
    }
    BackHandler(television && timed && !follow) { resumeFollowing() }
    val list = rememberLazyListState()
    LaunchedEffect(list, timed, television) {
        if (!television && timed) list.interactionSource.interactions.collect { event ->
            // Short flicks may start and finish within one frame. A programmatic
            // scroll to the current line never emits this interaction.
            if (event is DragInteraction.Start) follow = false
        }
    }
    LaunchedEffect(requested) {
        val index = requested ?: return@LaunchedEffect
        if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
    }
    LaunchedEffect(track.id, retry) {
        reading = true
        try {
            val fresh = retry > 0 && !session.offlineOnly
            val saved = if (fresh) null else library.downloads?.lyrics(track)
            val result = if (fresh) library.downloads?.refreshLyrics(track) ?: session.lyrics(track, refresh = true)
                else saved ?: session.lyrics(track)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val rows = result.lyricSheet()
            if (lines != rows) {
                follow = true
                requested = null
                active = -1
                word = -1
                lines = rows
                list.scrollToItem(0)
            }
            if (rows.isEmpty()) message = InterfaceLabel.NoLyrics
            if (saved != null && rows.isNotEmpty() && rows.all { it.phrases.isEmpty() }) {
                reading = false
                val updated = library.downloads?.upgradeLyrics(track, saved)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (updated != null) lines = updated.lyricSheet()
            }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) {
            message = if (lines.isEmpty()) InterfaceLabel.LyricsError else InterfaceLabel.LyricsRefreshError
        } finally { reading = false }
    }
    LaunchedEffect(player, track.id, lines, motion) {
        while (true) {
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null
            failed = library.playbackFailed
            seekable = library.seekable && !failed
            duration = library.duration
            val reduced = coroutineContext[MotionDurationScale]?.scaleFactor == 0f || motion == ScreenMotion.Off
            reducedMotion = reduced
            val pos = player.currentPosition
            positionMs = pos
            val frame = timeline.frame(pos, library.lyricSpeed)
            active = frame.current ?: -1
            word = frame.word ?: -1
            val hasWordTiming = active in lines.indices && lines[active].phrases.isNotEmpty()
            delay(if (playing && hasWordTiming && !reduced) minOf(frame.waitMs, 33L) else frame.waitMs)
        }
    }
    LaunchedEffect(active, follow, lines) {
        if (follow && timed && active < 0 && timeline.at(positionMs).current == null) list.scrollToItem(0)
        if (follow && active in lines.indices) {
            withFrameNanos { }
            val layout = list.layoutInfo
            val height = layout.visibleItemsInfo.firstOrNull { it.index == active }?.size
                ?: layout.visibleItemsInfo.firstOrNull()?.size ?: 0
            val offset = -((layout.viewportSize.height - height) / 2).coerceAtLeast(0)
            if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f ||
                kotlin.math.abs(active - list.firstVisibleItemIndex) > 6) list.scrollToItem(active, offset)
            else list.animateScrollToItem(active, offset)
        }
    }
    Row(toolbar, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val screenLabel = language[if (inline) InterfaceLabel.FullScreen else InterfaceLabel.ExitFullScreen]
        val screenAction = expand ?: close
        if (television) {
            Box(Modifier.focusRequester(screenButton)) { Key(screenLabel, click = screenAction) }
            if (timed && !follow) Key(language[InterfaceLabel.ResumeLyrics], click = ::resumeFollowing)
            Spacer(Modifier.weight(1f))
        } else if (inline) {
            if (timed && !follow) {
                TextButton(::resumeFollowing, Modifier.weight(1f)) { Text(language[InterfaceLabel.ResumeLyrics], color = lime) }
            } else if (lines.isNotEmpty()) {
                LyricSyncLabel(language[timeline.syncLabel], Modifier.weight(1f))
            } else Spacer(Modifier.weight(1f))
            PhoneIcon(screenLabel, R.drawable.oh_expand_player, screenAction)
        } else {
            Box(Modifier.weight(1f)) {
                TextButton(close, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(20.dp), tint = lettering)
                    Spacer(Modifier.width(6.dp))
                    Text(screenLabel, color = lettering)
                }
            }
        }
        if (!inline) {
            if (lines.isNotEmpty() && !offline && !session.offlineOnly) {
                val label = language[if (reading) InterfaceLabel.LoadingLyrics else InterfaceLabel.RefreshLyrics]
                val refresh = { if (!reading) { reading = true; retry++ }; Unit }
                if (television) Key(label, click = refresh)
                else PhoneIcon(label, R.drawable.oh_refresh_cw, click = refresh)
            }
            val (label, icon) = when {
                reconnecting -> InterfaceLabel.Pause to Transport.Pause
                failed -> InterfaceLabel.Retry to Transport.Retry
                playing -> InterfaceLabel.Pause to Transport.Pause
                else -> InterfaceLabel.Play to Transport.Play
            }
            TransportKey(language[label], icon, primary = true, click = library::toggle)
        }
    }
    if (!inline) Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (television) {
            Cover(session, track, Modifier.size(64.dp))
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(track.title, fontSize = if (television) 23.sp else 18.sp, color = lime, maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = muted)
        }
        if (timed && !follow) {
            if (television && seekable) Text(language[InterfaceLabel.SeekLyric], color = muted, modifier = Modifier.weight(1f), maxLines = 2)
            else if (!television) Box(Modifier.fillMaxWidth(.45f), contentAlignment = Alignment.CenterEnd) {
                Key(language[InterfaceLabel.ResumeLyrics], selected = true, click = ::resumeFollowing)
            }
        } else if (!television && lines.isNotEmpty()) {
            LyricSyncLabel(language[timeline.syncLabel], Modifier.fillMaxWidth(.4f))
        }
    }
    if (lines.isEmpty()) {
        Text(language[message ?: InterfaceLabel.LoadingLyrics], color = muted)
        if (message != null) Key(language[InterfaceLabel.Retry]) { retry++ }
    } else if (message != null) {
        Text(language[InterfaceLabel.LyricsRefreshError], color = muted)
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f)) {
        itemsIndexed(lines) { index, line ->
            val stamp = line.seekTarget(duration)
            val browse = television && (!timed || !follow)
            val canJump = stamp != null && seekable && (!television || browse)
            val token = occurrence
            val click: () -> Unit = {
                val target = line.seekTarget(library.duration)
                if (target != null && library.occurrence.value == token && library.current?.id == track.id && library.seekable) {
                    library.seekPosition(target)
                    resumeFollowing()
                }
            }
            val focus = remember { FocusRequester() }
            if (browse && requested == index) LaunchedEffect(index) {
                focus.requestFocus()
                requested = null
            }
            LyricText(
                line = line,
                active = index == active,
                word = if (index == active) word else -1,
                positionMs = if (index == active) positionMs else -1L,
                reducedMotion = reducedMotion,
                tv = television,
                browse = browse,
                inline = inline,
                focus = focus,
                seek = if (canJump) click else null
            )
        }
    }
}

@Composable
private fun LyricSyncLabel(label: String, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.CenterEnd) {
        Text(label, color = lime, fontSize = 13.sp, lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LyricText(
    line: LyricRow,
    active: Boolean,
    word: Int,
    positionMs: Long,
    reducedMotion: Boolean,
    tv: Boolean,
    browse: Boolean,
    inline: Boolean,
    focus: FocusRequester,
    seek: (() -> Unit)?
) {
    var focused by remember { mutableStateOf(false) }
    val modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { focused = it.isFocused }
    val shape = RoundedCornerShape(10.dp)
    val background = when {
        focused -> lime
        active -> lime.copy(alpha = .10f)
        else -> Color.Transparent
    }
    val color = when {
        focused -> ink
        active && line.phrases.isEmpty() -> lime
        active -> lettering
        else -> muted
    }
    val text = if (active && line.phrases.isNotEmpty()) {
        highlightedWords(
            line = line,
            word = word,
            accent = if (focused) ink else lime,
            positionMs = positionMs,
            pastColor = if (focused) ink else lettering,
            upcomingColor = if (focused) ink.copy(alpha = 0.62f) else muted,
            reducedMotion = reducedMotion
        )
    } else {
        highlightedWords(line, word, if (focused) ink else lime)
    }
    val label: @Composable (Modifier) -> Unit = { textModifier ->
        val size = if (inline) (if (tv) 20 else 18) else if (tv) 26 else 21
        Text(text, color = color, fontSize = size.sp, lineHeight = (size + 8).sp,
            modifier = textModifier.heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 9.dp))
    }
    if (seek != null) Surface(onClick = seek, modifier = modifier, color = background, shape = shape) { label(Modifier) }
    else label(modifier.background(background, shape).focusable(enabled = browse))
}

@Composable
internal fun highlightedWords(
    line: LyricRow,
    word: Int,
    accent: Color = lime,
    positionMs: Long = -1L,
    pastColor: Color = lettering,
    upcomingColor: Color = muted,
    reducedMotion: Boolean = false
) = buildAnnotatedString {
    if (line.phrases.isEmpty() || (word < 0 && positionMs < 0L)) {
        append(line.text)
        return@buildAnnotatedString
    }
    line.phrases.forEachIndexed { i, part ->
        val isActive = i == word || (word < 0 && positionMs >= 0L && part.active(positionMs))
        val partEnd = part.endMs
        val isPast = when {
            word >= 0 -> i < word
            positionMs >= 0L -> partEnd != null && positionMs >= partEnd
            else -> false
        }
        when {
            part.text.isBlank() -> append(part.text)
            isActive -> {
                val start = part.startMs
                val end = part.endMs
                val rawProgress = if (reducedMotion || positionMs < 0L || start == null || end == null || end <= start) {
                    1f
                } else {
                    ((positionMs - start).toFloat() / (end - start).toFloat()).coerceIn(0f, 1f)
                }
                val smooth = rawProgress * rawProgress * (3f - 2f * rawProgress)
                val leadLen = part.text.length - part.text.trimStart().length
                val trailStart = part.text.trimEnd().length
                if (leadLen > 0) {
                    withStyle(SpanStyle(color = pastColor)) {
                        append(part.text.substring(0, leadLen))
                    }
                }
                val activeColor = if (reducedMotion) accent else lerp(upcomingColor, accent, 0.65f + 0.35f * smooth)
                val bgAlpha = if (reducedMotion) 0.16f else 0.10f + 0.12f * smooth
                val glow = if (accent == pastColor) {
                    null
                } else {
                    Shadow(
                        color = accent.copy(alpha = if (reducedMotion) 0.24f else 0.18f + 0.26f * smooth),
                        blurRadius = if (reducedMotion) 5f else 4f + 8f * smooth
                    )
                }
                withStyle(
                    SpanStyle(
                        color = activeColor,
                        fontWeight = FontWeight.Bold,
                        background = accent.copy(alpha = bgAlpha),
                        shadow = glow
                    )
                ) {
                    append(part.text.substring(leadLen, trailStart))
                }
                if (trailStart < part.text.length) {
                    withStyle(SpanStyle(color = upcomingColor)) {
                        append(part.text.substring(trailStart))
                    }
                }
            }
            isPast -> withStyle(SpanStyle(color = pastColor)) { append(part.text) }
            else -> withStyle(SpanStyle(color = upcomingColor)) { append(part.text) }
        }
    }
}
