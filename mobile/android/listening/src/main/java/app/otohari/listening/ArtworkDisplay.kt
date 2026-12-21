package app.otohari.listening

import android.view.KeyEvent
import app.otohari.core.QuickHistory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.InterfaceLabel
import app.otohari.core.LyricTimeline
import app.otohari.core.LyricRow
import app.otohari.core.lyricSheet
import app.otohari.core.lyrics
import kotlinx.coroutines.CancellationException
import app.otohari.core.DroppedNeedle
import app.otohari.core.SeekStyle
import app.otohari.core.Track
import app.otohari.core.PlayerField
import app.otohari.core.LayoutTarget
import app.otohari.core.albumPin
import app.otohari.home.HomeModel
import app.otohari.core.upcomingPositions
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.delay

private enum class ArtworkPane { Display, Controls, Browser, Timer, Lyrics, Suggestions, SavedQueues, Playlist }

/** One focus target. Media keys still go through the normal playback session. */
@Composable
internal fun ArtworkDisplay(account: DroppedNeedle.Session, library: LibraryPlayer, queue: List<Track>,
                            index: Int, playing: Boolean, foreground: Boolean, expired: () -> Unit,
                            home: HomeModel, history: MutableState<QuickHistory>, fullQueue: () -> Unit,
                            playlistEdited: (Boolean) -> Unit, rate: (Track) -> Unit) {
    val song = queue.getOrNull(index) ?: return
    val language = LocalLanguage.current.active
    val player = library.player
    val reconnecting by library.reconnecting.collectAsState()
    val token by library.occurrence.collectAsState()
    // Changing songs resets the timeline, not the listener's place in the controls.
    var pane by remember(library) { mutableStateOf(ArtworkPane.Display) }
    var returnTo by remember(library) { mutableStateOf(ArtworkPane.Display) }
    fun controls() {
        returnTo = pane
        pane = ArtworkPane.Controls
    }
    val station by library.stationStatus.collectAsState()
    val allowSuggestions = library.allowsSuggestions()
    val sleep by library.sleep.label.collectAsState()
    val saved by library.savedQueues.collectAsState()
    // Hold the actual selection across radio advances and queue changes.
    var playlist by remember(account) { mutableStateOf<PlaylistTool.Add?>(null) }
    var queueReturn by remember(library, account) { mutableStateOf<SavedQueuePosition?>(null) }
    fun addToPlaylist(songs: List<Track>) {
        if (songs.isNotEmpty() && !account.offlineOnly) playlist = PlaylistTool.Add(songs.toList())
    }
    playlist?.let { selection ->
        Column(Modifier.fillMaxSize().artworkBackground().padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PlaylistTools(account, selection, home.storageKey, true, expired, home::reconcilePlaylist) { dirty ->
                playlist = null
                playlistEdited(dirty)
            }
        }
        return
    }
    if (pane == ArtworkPane.SavedQueues) {
        val store = saved
        if (store == null) {
            LaunchedEffect(Unit) { controls() }
        } else Column(Modifier.fillMaxSize().artworkBackground().padding(24.dp)) {
            SavedQueueList(library, store, account, expired, playlist = { tracks, position ->
                queueReturn = position
                pane = ArtworkPane.SavedQueues
                addToPlaylist(tracks)
            }, television = true, initialReview = queueReturn?.id, downloadsOnly = queueReturn?.downloadsOnly ?: false,
                loaded = { pane = ArtworkPane.Display }, close = ::controls)
        }
        return
    }
    var lyrics by remember { mutableStateOf(false) }
    if (pane == ArtworkPane.Browser) {
        Box(Modifier.fillMaxSize().artworkBackground()) {
            QuickBrowser(account, library, song, home, history, expired, foreground, ::addToPlaylist) { selected ->
                if (selected) pane = ArtworkPane.Display else controls()
            }
        }
        return
    }
    if (pane == ArtworkPane.Timer) {
        SleepPanel(library, true, ::controls)
        return
    }
    if (pane == ArtworkPane.Lyrics) {
        BackHandler(onBack = ::controls)
        Column(Modifier.fillMaxSize().artworkBackground().padding(20.dp)) {
            Lyrics(account, song, library, true, close = ::controls)
        }
        return
    }
    if (pane == ArtworkPane.Suggestions) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SuggestionList(account, library, queue, true, expired, ::controls)
        }
        return
    }
    val radio by library.radioStatus.collectAsState()
    val timeline by library.preferences.timeline.collectAsState()
    var position by remember(token) { mutableLongStateOf(0L) }
    var length by remember(token) { mutableLongStateOf(0L) }
    var buffered by remember(token) { mutableLongStateOf(0L) }
    LaunchedEffect(player, token, foreground) {
        while (foreground) {
            position = player.currentPosition
            length = library.duration
            buffered = library.availablePosition
            delay(500)
        }
    }
    val peaks = waveformPeaks(library, song, length, foreground, requested = timeline.style == SeekStyle.Waveform)
    val label = when {
        library.playbackFailed && !reconnecting -> "Retry"
        radio == app.otohari.playback.RadioStatus.Finding -> language[InterfaceLabel.StopAutoplay]
        playing || reconnecting -> "Pause"
        else -> "Play"
    }
    if (pane == ArtworkPane.Controls) {
        BackHandler { pane = ArtworkPane.Display }
        val target = remember { FocusRequester() }
        val restore = returnTo.takeUnless {
            (it == ArtworkPane.Playlist && account.offlineOnly) ||
                (it == ArtworkPane.Suggestions && !allowSuggestions) || (it == ArtworkPane.SavedQueues && saved == null)
        } ?: ArtworkPane.Display
        fun focusFor(button: ArtworkPane) = if (button == restore) Modifier.focusRequester(target) else Modifier
        LaunchedEffect(Unit) {
            withFrameNanos { }
            target.requestFocus()
        }
        Row(Modifier.fillMaxSize().artworkBackground().padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Cover(account, song, Modifier.aspectRatio(1f, matchHeightConstraintsFirst = true))
            }
            Column(Modifier.weight(1.15f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(song.title, fontWeight = FontWeight.Bold, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(song.artist, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                SeekRow(library, song, false, library.seekable && length > 0,
                    position, length, buffered, foreground, timeline, peaks)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Key(label, click = library::toggle)
                    PlayerVolume(library, television = true)
                    Box(focusFor(ArtworkPane.Browser)) {
                        Key(if (history.value.atRoot) "Choose music" else "Resume browsing") { pane = ArtworkPane.Browser }
                    }
                    Key(language[InterfaceLabel.FullQueue], click = fullQueue)
                    Box(focusFor(ArtworkPane.Lyrics)) { Key(language[InterfaceLabel.FullLyrics]) { pane = ArtworkPane.Lyrics } }
                    VisualChoices(library) { pane = ArtworkPane.Display }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Key("Rate & favorite") { rate(song) }
                    if (!account.offlineOnly) Box(focusFor(ArtworkPane.Playlist)) {
                        Key("Add to playlist") {
                            returnTo = ArtworkPane.Playlist
                            addToPlaylist(listOf(song))
                        }
                    }
                    ShuffleButton(library, index)
                    if (library.listeningAlong.collectAsState().value == null) RepeatButton(player)
                    Box(focusFor(ArtworkPane.Timer)) {
                        Key(sleep?.let { "Sleep · $it" } ?: "Sleep timer", sleep != null) { pane = ArtworkPane.Timer }
                    }
                    PlaybackSpeed(library)
                    SignalShortcut(account, library, song, television = true) { _, show -> Key(LocalLanguage.current.active[InterfaceLabel.SignalPath], click = show) }
                    song.albumPin?.let { album ->
                        PinButton(album, home, specifyKind = true) { title, click -> Key(title, click = click) }
                    }
                }
                NextPanel(library, queue, index, showQueue = { pane = ArtworkPane.Display },
                    artworkBack = focusFor(ArtworkPane.Display))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (saved != null) Box(focusFor(ArtworkPane.SavedQueues)) {
                        Key(language[InterfaceLabel.SavedQueues]) {
                            queueReturn = null
                            pane = ArtworkPane.SavedQueues
                        }
                    }
                    if (allowSuggestions) Box(focusFor(ArtworkPane.Suggestions)) {
                        Key(language[InterfaceLabel.QueueSuggestions]) { pane = ArtworkPane.Suggestions }
                    }
                }
            }
        }
        return
    }
    val requester = remember { FocusRequester() }
    val start by library.windowStart.collectAsState()
    val count = library.queueCount(start, queue.size)
    val name by library.queueName.collectAsState()
    val remaining by library.sleep.remainingTracks.collectAsState()
    val next = upcomingPositions(index, queue.size, repeatMode(player), remaining).firstOrNull()
    var hints by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { requester.requestFocus() }
    LaunchedEffect(playing, lyrics, foreground) {
        hints = true
        if (playing && foreground) { delay(6000); hints = false }
    }
    Row(Modifier.fillMaxSize().artworkBackground()
        .focusRequester(requester).onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            if (key.keyCode != KeyEvent.KEYCODE_DPAD_LEFT && key.keyCode != KeyEvent.KEYCODE_DPAD_RIGHT &&
                key.keyCode != KeyEvent.KEYCODE_DPAD_UP && key.keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return@onPreviewKeyEvent false
            if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (library.listeningAlong.value?.jam?.host == true) library.previous() else player.seekToPreviousMediaItem()
                KeyEvent.KEYCODE_DPAD_RIGHT -> library.next()
                KeyEvent.KEYCODE_DPAD_UP -> lyrics = !lyrics
                else -> controls()
            }
            true
        }.clickable(onClickLabel = label, onClick = library::toggle).padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            val mode by library.preferences.visualizer.collectAsState()
            val grids by library.preferences.grids.collectAsState()
            val overrideTarget by library.preferences.layoutOverride.collectAsState()
            PlayerVisual(account, library, song, mode, Modifier.aspectRatio(1f, matchHeightConstraintsFirst = true), foreground, interactive = false,
                artwork = (overrideTarget ?: LayoutTarget.TV).resolve(grids)?.item(PlayerField.Artwork))
        }
        Column(Modifier.weight(1.03f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(station?.station?.label ?: name?.name ?: "NOW PLAYING", color = lime, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.title, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 38.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(song.artist, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (lyrics && foreground) key(song.id) { DisplayLyrics(account, song, library) }
            else if (song.album.isNotBlank()) Text(song.album, color = muted, fontSize = 17.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val progress = if (length > 0) (position.toFloat() / length).coerceIn(0f, 1f) else 0f
            val loaded = if (length > 0) (buffered.toFloat() / length).coerceIn(progress, 1f) else 0f
            Rail(timeline.style, progress, loaded, peaks, foreground && player.isPlaying, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(timeline.stamp(position, length), color = muted, fontSize = 14.sp)
                Text((start + index + 1).toString() + " / " + count.label, color = muted, fontSize = 14.sp)
            }
            val caption = when {
                reconnecting -> "Reconnecting…"
                library.playbackFailed && !reconnecting -> "Can’t stream this track"
                radio != null -> radio?.let { language[it.message] }.orEmpty()
                remaining == 1 -> "Sleep after this song"
                next == index -> "Repeating this song"
                next != null -> "Up next  ·  " + queue[next].title
                else -> ""
            }
            Text(caption, color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            val up = language[if (lyrics) InterfaceLabel.HideLyrics else InterfaceLabel.Lyrics]
            Text(if (hints) "↑  $up    ↓  Controls & Up next    ← / →  Skip    Select  $label" else "",
                color = muted, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2)
        }
    }
}

@Composable
private fun DisplayLyrics(account: DroppedNeedle.Session, song: Track, library: LibraryPlayer) {
    var current by remember { mutableStateOf<LyricRow?>(null) }
    var next by remember { mutableStateOf<String?>(null) }
    var word by remember { mutableIntStateOf(-1) }
    val language = LocalLanguage.current.active
    var message by remember { mutableStateOf<InterfaceLabel?>(InterfaceLabel.LoadingLyrics) }
    LaunchedEffect(song.id) {
        val rows = try { account.lyrics(song).lyricSheet() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = InterfaceLabel.LyricsError; return@LaunchedEffect }
        val timeline = LyricTimeline(rows)
        if (!timeline.timed) {
            message = if (rows.isEmpty()) InterfaceLabel.NoLyrics else InterfaceLabel.UntimedLyrics
            return@LaunchedEffect
        }
        message = null
        while (true) {
            val player = library.player
            val frame = timeline.frame(player.currentPosition, library.lyricSpeed)
            current = frame.current?.let { rows[it] }
            next = frame.next?.let { rows[it].text }
            word = frame.word ?: -1
            delay(frame.waitMs)
        }
    }
    Column(Modifier.fillMaxWidth().heightIn(max = 130.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val row = current
        if (row == null) {
            val hint = if (message == InterfaceLabel.UntimedLyrics) " · ↓ " + language[InterfaceLabel.FullLyrics] else ""
            Text((message?.let { language[it] } ?: "♪") + hint, color = lime, fontSize = 18.sp)
        }
        else Text(highlightedWords(row, word), color = if (row.phrases.isEmpty()) lime else lettering,
            fontSize = 24.sp, lineHeight = 28.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(next.orEmpty(), color = muted, fontSize = 17.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Modifier.artworkBackground(): Modifier =
    if (LocalPlayerBackground.current) this else background(Brush.horizontalGradient(listOf(panel, ink)))
