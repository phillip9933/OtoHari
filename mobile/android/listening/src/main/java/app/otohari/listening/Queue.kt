package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.media3.common.Player
import app.otohari.core.GuestDJMode
import app.otohari.core.InterfaceLabel
import app.otohari.core.PlayerPane
import app.otohari.core.QueueCount
import app.otohari.core.QueueHit
import app.otohari.core.UpcomingOrder
import app.otohari.core.upcomingPositions
import app.otohari.core.UpcomingEdit
import app.otohari.core.OfflineQueueReview
import app.otohari.core.QueueSnapshot
import app.otohari.core.Track
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.launch

@Composable
internal fun LibraryPlayer.queueCount(start: Int, loaded: Int): QueueCount {
    val remaining by remainingSongs.collectAsState()
    return QueueCount(start, loaded, remaining)
}

@Composable
internal fun QueueCover(library: LibraryPlayer, song: Track?, size: Int, cacheOnly: Boolean = false) {
    val offline by library.preferences.offlineOnly.collectAsState()
    val local = offline || cacheOnly
    val album = song?.artworkId
    val version = if (album != null && !local) library.coverVersion(album) else null
    // Rows are keyed by queue position, which can be reassigned by a move or shuffle.
    var cover by remember(library, album, local, version) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(library, album, local, version) { cover = song?.let { library.queueThumbnail(it, local) } }
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(6.dp)).background(panel),
        contentAlignment = Alignment.Center) {
        val image = cover
        if (image == null) Icon(painterResource(R.drawable.oh_eighth_note), null, Modifier.size(18.dp), tint = muted)
        else Image(image.asImageBitmap(), null, Modifier.fillMaxSize().testTag("queue-cover"), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun QueueHeading(group: UpcomingOrder.Group?) {
    val language = LocalLanguage.current.active
    when (group) {
        UpcomingOrder.Group.Picks -> Text(language[InterfaceLabel.UpNext], color = lime)
        UpcomingOrder.Group.Original -> Text(language[InterfaceLabel.ContinueQueue], color = muted)
        null -> Unit
    }
}

@Composable
private fun RowScope.QueuePanelLabel(iconOnly: Boolean, counter: String?) {
    val language = LocalLanguage.current.active
    Icon(painterResource(R.drawable.oh_list_music), if (iconOnly) language[InterfaceLabel.PlayQueue] else null,
        Modifier.size(20.dp))
    if (!iconOnly) {
        Text(language[InterfaceLabel.PlayQueue], Modifier.weight(1f).padding(horizontal = 8.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (counter != null) Text(counter, fontSize = 13.sp)
    }
}

@Composable
private fun QueuePanelPosition(active: Boolean, number: Int) {
    val language = LocalLanguage.current.active
    Box(Modifier.widthIn(min = 30.dp), contentAlignment = Alignment.Center) {
        if (active) Icon(painterResource(R.drawable.oh_audio_lines),
            language[InterfaceLabel.NowPlaying], Modifier.size(18.dp), tint = lime)
        else Text(number.toString(), color = muted, fontSize = 13.sp)
    }
}

// The editor has no queue or network session. Keep the preview rows non-interactive.
@Composable
internal fun QueuePanelSample() {
    val sample = LocalCaptionSample.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val iconOnly = maxWidth < 120.dp
        val showArt = maxWidth >= 220.dp
        val showSongs = maxHeight >= 100.dp && !iconOnly
        Column {
            CompositionLocalProvider(LocalContentColor provides lime) {
                Row(Modifier.fillMaxWidth().height(48.dp).background(panel, androidx.compose.foundation.shape.CircleShape)
                    .padding(horizontal = 10.dp), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    QueuePanelLabel(iconOnly, if (showArt) "${sample.position} / ${CaptionSample.entries.size}" else null)
                }
            }
            if (showSongs) CaptionSample.entries.drop(sample.ordinal).take(3).forEach { song ->
                Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                    QueuePanelPosition(song == sample, song.position)
                    if (showArt) SampleSunset(Modifier.padding(start = 6.dp).size(34.dp))
                    Column(Modifier.padding(horizontal = 10.dp)) {
                        Text(song.title, color = if (song == sample) lime else lettering, maxLines = 1,
                            fontWeight = if (song == sample) FontWeight.Bold else FontWeight.Normal,
                            overflow = TextOverflow.Ellipsis)
                        Text(song.artist, color = muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                HorizontalDivider(color = muted.copy(alpha = .2f))
            }
        }
    }
}

/** A scrollable layout tile. The separate Up next tile follows repeat and sleep rules. */
@Composable
internal fun EmbeddedQueue(library: LibraryPlayer, songs: List<Track>, current: Int, television: Boolean, open: () -> Unit) {
    val order by library.upcoming.collectAsState()
    val start by library.windowStart.collectAsState()
    val count = library.queueCount(start, songs.size)
    val live by library.listeningAlong.collectAsState()
    val generation = library.queueID
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val iconOnly = maxWidth < 120.dp
        val showArt = maxWidth >= 220.dp
        val headerOnly = live != null || maxHeight < 100.dp || iconOnly
        val showCount = maxWidth >= 220.dp && current in songs.indices && live == null
        var focused by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize()) {
            Button(onClick = open, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).onFocusChanged { focused = it.isFocused },
                colors = ButtonDefaults.buttonColors(if (focused) lime else panel, if (focused) ink else lime),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                QueuePanelLabel(iconOnly, if (showCount) "${start + current + 1} / ${count.label}" else null)
            }
            if (headerOnly || current !in songs.indices) return@Column
            // Anchor on open or replacement only. Advances shouldn't steal the remote's focus.
            key(generation) {
                val scroll = rememberLazyListState(initialFirstVisibleItemIndex = current)
                // Keep the last song legible when the list reaches its end.
                val fade = if (!scroll.canScrollForward) Modifier else Modifier
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithCache {
                        val edge = minOf(size.height * .18f, 24.dp.toPx())
                        val mask = Brush.verticalGradient(listOf(Color.Black, Color.Transparent),
                            startY = size.height - edge, endY = size.height)
                        onDrawWithContent {
                            drawContent()
                            drawRect(mask, blendMode = BlendMode.DstIn)
                        }
                    }
                LazyColumn(Modifier.fillMaxWidth().weight(1f).then(fade), state = scroll) {
                    itemsIndexed(songs, key = { position, _ -> start + position }) { position, song ->
                        val active = position == current
                        val destination = QueueHit(position, song.id, start)
                        QueueHeading(order.heading(position, current))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            QueuePanelPosition(active, start + position + 1)
                            MusicRow(song.title, song.artist, active, compact = !television, queueRow = true,
                                leading = if (showArt) ({ QueueCover(library, song, if (television) 48 else 34) }) else null) {
                                if (generation == library.queueID && library.listeningAlong.value == null &&
                                    destination.matches(library.queue, library.windowStart.value)) library.jump(position)
                            }
                        }
                        HorizontalDivider(color = muted.copy(alpha = .2f))
                    }
                }
            }
        }
    }
}

@Composable
internal fun QueueRefill(library: LibraryPlayer, status: LibraryPlayer.Refill, beforeRetry: () -> Unit = {}) {
    val language = LocalLanguage.current.active
    when (status) {
        LibraryPlayer.Refill.Loading -> Text(language[InterfaceLabel.LoadingSongs], color = muted)
        LibraryPlayer.Refill.Retry -> Key(language[InterfaceLabel.RetryLoadingSongs]) {
            beforeRetry()
            library.retryRefill()
        }
    }
}

/** Keep the header available at any position. A pull on a song returns
 * only from the top, never in the middle of scrolling through earlier songs. */
@Composable
private fun Modifier.queueReturn(back: (() -> Unit)?, list: LazyListState? = null, enabled: Boolean = true): Modifier {
    if (back == null) return this
    return dragPage(PlayerPane.Queue, vertical = true,
        target = { SwipeTarget.Player(PlayerPane.Playing) },
        accepts = { step -> step == -1 && enabled && (list == null || !list.canScrollBackward && !list.isScrollInProgress) },
        move = { back() })
}

@Composable
internal fun ColumnScope.Queue(library: LibraryPlayer, tracks: List<Track>, index: Int, television: Boolean,
                               session: app.otohari.core.DroppedNeedle.Session, expired: () -> Unit, savePlaylist: (List<Track>) -> Unit, more: (Track) -> Unit) {
    Queue(library, tracks, index, television, session, expired, savePlaylist, back = null, more = more)
}

@Composable
internal fun ColumnScope.Queue(library: LibraryPlayer, tracks: List<Track>, index: Int, television: Boolean,
                               session: app.otohari.core.DroppedNeedle.Session, expired: () -> Unit, savePlaylist: (List<Track>) -> Unit,
                               back: (() -> Unit)?, backLabel: String = LocalLanguage.current.active[InterfaceLabel.NowPlaying], swipeToPlayer: Boolean = false,
                               jamLayout: app.otohari.core.HomeLayout? = null,
                               more: (Track) -> Unit) {
    @Composable
    fun ColumnScope.Content(short: Boolean) {
        QueueContents(library, tracks, index, television, session, expired, savePlaylist, back,
            backLabel, swipeToPlayer, jamLayout, more, short)
    }
    if (television) Content(false) else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        // The queue may be one pane of a tablet, or share a short window with a dock.
        // Leave room for a title, two selection rows and a tappable song even at large text.
        val extraText = (androidx.compose.ui.platform.LocalDensity.current.fontScale - 1f).coerceAtLeast(0f)
        val short = maxHeight - LocalDockInset.current < (260 + 100 * extraText).dp
        Column(Modifier.fillMaxSize()) { Content(short) }
    }
}

@Composable
private fun ColumnScope.QueueContents(
    library: LibraryPlayer, tracks: List<Track>, index: Int, television: Boolean,
    session: app.otohari.core.DroppedNeedle.Session, expired: () -> Unit, savePlaylist: (List<Track>) -> Unit,
    back: (() -> Unit)?, backLabel: String, swipeToPlayer: Boolean, jamLayout: app.otohari.core.HomeLayout?,
    more: (Track) -> Unit, short: Boolean
) {
    val live by library.listeningAlong.collectAsState()
    val saved by library.savedQueues.collectAsState()
    val name by library.queueName.collectAsState()
    val previous by library.previousTitle.collectAsState(initial = null)
    val order by library.upcoming.collectAsState()
    var finding by remember(library.queueID, live != null) { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var showJam by remember(session) { mutableStateOf(false) }
    // Joining changes the queue and removes its options. Keep the Jam dialog alive until dismissed.
    if (showJam) JamPanel(session, library, expired, null, jamLayout ?: app.otohari.core.HomeLayout.restore()) { showJam = false }
    var offline by remember(library) { mutableStateOf<OfflineQueueReview?>(null) }
    var confirming by remember(library) { mutableStateOf(false) }
    var changed by remember(library) { mutableStateOf(false) }
    var restored by remember { mutableIntStateOf(0) }
    var showSaved by remember { mutableStateOf(false) }
    if (showSaved && saved != null) {
        SavedQueueList(library, checkNotNull(saved), session, expired, { songs, _ -> savePlaylist(songs) }, television) {
            showSaved = false
        }
        if (television) return
    }
    val paged by library.hasMoreSongs.collectAsState()
    val start by library.windowStart.collectAsState()
    // One stable controls item precedes the phone songs. Keep queue operations in
    // occurrence coordinates, translating only when we interact with the list.
    val prefix = if (television) 0 else 1
    val list = if (live == null && index in tracks.indices)
        rememberLazyListState(initialFirstVisibleItemIndex = if (index == 0) 0 else index + prefix)
    else null
    val scope = rememberCoroutineScope()
    val language = LocalLanguage.current.active
    val count = library.queueCount(start, tracks.size)
    val positionLabel = count.position(index, language)
    fun openOptions() {
        offline = library.reviewOfflineQueue()
        options = true
    }
    val savedLabel = language[InterfaceLabel.SavedQueues]
    val station by library.stationStatus.collectAsState()
    val wholeQueue = station == null && (tracks.size > 1 || !paged)
    val canEdit = !television && list != null && (wholeQueue || index < tracks.lastIndex) && order.count == tracks.size
    // A track can occur more than once. Bind selected positions to this queue window.
    val selection = if (television || list == null) null else remember(list, library.queueID, tracks, order, start) {
        InlineSelection(list)
    }
    val rows = selection?.let { remember(it) { InlineRows(tracks) } }
    val selecting = selection?.rows != null
    var inlineEditing by remember(library.queueID, canEdit) { mutableStateOf(false) }
    if (!television) BackHandler(inlineEditing && !showSaved && !finding) { inlineEditing = false }
    val returnToPlayer = back?.takeIf { swipeToPlayer }
    val bottomSpace = if (short) 0.dp else 16.dp
    if (short && selection != null && selecting) {
        SelectionBar(selection, session, jamLayout ?: app.otohari.core.HomeLayout.restore(), library, expired,
            playlist = savePlaylist, singleRow = true)
    } else Row(Modifier.queueReturn(returnToPlayer), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (television) 6.dp else 0.dp)) {
        val title = live?.jam?.name ?: name?.name
        if (television) {
            Text(title ?: language[InterfaceLabel.Queue], Modifier.weight(1f), color = lime, fontSize = 20.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (live == null && tracks.isNotEmpty()) Key(language[InterfaceLabel.QueueMenu], click = ::openOptions)
            if (live == null && saved != null) Key(savedLabel) { showSaved = true }
        } else {
            if (back != null) AlbumIcon(backLabel, R.drawable.oh_chevron_down, raised = false) {
                if (selecting) selection?.close() else back()
            }
            Column(Modifier.weight(1f)) {
                Text(title ?: language[InterfaceLabel.PlayQueue], color = lime, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    lineHeight = 22.sp, maxLines = if (short) 1 else 2, overflow = TextOverflow.Ellipsis)
                if (!short && list != null && (title != null || paged || start > 0))
                    Text(positionLabel, color = muted, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (list == null && live == null && saved != null) AlbumIcon(savedLabel, R.drawable.oh_list_video) { showSaved = true }
            if (canEdit && !selecting) AlbumIcon(if (inlineEditing) language[InterfaceLabel.QueueEditDone] else language[InterfaceLabel.QueueEdit],
                if (inlineEditing) R.drawable.oh_check else R.drawable.oh_pencil, active = inlineEditing) { inlineEditing = !inlineEditing }
            if (!selecting && live == null && (tracks.isNotEmpty() || !session.offlineOnly)) AlbumIcon(language[InterfaceLabel.QueueMenu], R.drawable.oh_ellipsis_vertical, click = ::openOptions)
        }
    }

    @Composable
    fun JamActions() {
        if (!session.offlineOnly && (television || live != null)) Row(verticalAlignment = Alignment.CenterVertically) {
            if (television) {
                JamButton(session, library, expired)
                if (library.downloads?.online != false) TVJamGuestShortcut(session, live, expired)
            } else SecondaryButton({ showJam = true }, Modifier.weight(1f)) {
                Icon(painterResource(R.drawable.oh_users_round), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(language[InterfaceLabel.SavedJams])
            }
            if (live == null) AccountQueueButton(session, library, true, expired, {}, language[InterfaceLabel.QueueServices])
            else {
                val stop = if (live?.jam?.host == true) language[InterfaceLabel.QueueStopHosting] else language[InterfaceLabel.QueueStopListening]
                if (television) Key(stop) { library.stopListeningAlong() }
                else {
                    Spacer(Modifier.width(8.dp))
                    TextButton({ library.stopListeningAlong() }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stop) }
                }
            }
        }
    }
    if (television) JamActions()

    val jam = live?.jam
    if (jam != null) {
        val held by library.jamPaused.collectAsState()
        @Composable
        fun Transport() {
            if (!television) Spacer(Modifier.height(10.dp))
            if (jam.host) {
                if (television) JamHostKeys(library, held) else JamHostTransport(library, held)
            } else {
                JamPlaybackAction(if (held) language[InterfaceLabel.QueueRejoin] else language[InterfaceLabel.QueuePauseHere], if (held) R.drawable.oh_play else R.drawable.oh_pause) { library.pauseJam(!held) }
                Text(if (held) language[InterfaceLabel.QueuePausedHere] else if (jam.playing) language[InterfaceLabel.QueueListening] else language[InterfaceLabel.QueueHostPaused], color = muted)
            }
        }
        if (television) Transport()
        val upcoming = rememberLazyListState()
        val bottom = if (television) 0.dp else LocalDockInset.current + bottomSpace
        LazyColumn(Modifier.weight(1f).queueReturn(returnToPlayer, upcoming), state = upcoming,
            contentPadding = PaddingValues(bottom = bottom)) {
            if (!television) item {
                Column {
                    JamActions()
                    Transport()
                }
            }
            itemsIndexed(jam.upcoming, key = { _, song -> song.id }) { index, song ->
                val label = song.track?.let { it.title + " · " + it.artist } ?: language[InterfaceLabel.QueueSongUnavailable]
                val playable = jam.host && !held && index > 0 && song.track != null
                if (!television) JamTrack(library, song.track, current = index == 0,
                    click = if (playable) ({ library.playJamSong(jam.id, jam.upcoming.first().id, song.id) }) else null,
                    directPlay = playable)
                else RequestRow(!playable) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QueueCover(library, song.track, if (television) 52 else 44)
                        if (playable) Key(label) {
                            library.playJamSong(jam.id, jam.upcoming.first().id, song.id)
                        } else Text(label, color = if (index == 0) lime else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
        return
    }

    val guestDJ by library.guestDJ.collectAsState()
    var showDjPicker by remember { mutableStateOf(false) }
    val refill by library.queueRefill.collectAsState()
    val origin = library.queueID
    if (options) AlertDialog(onDismissRequest = { options = false },
        title = { Text(language[InterfaceLabel.QueueOptions]) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (list != null) {
                    if (!television && live == null) {
                        if (saved != null) MenuAction(false, R.drawable.oh_list_video, savedLabel) {
                            options = false
                            showSaved = true
                        }
                        if (selection != null && rows != null) MenuAction(false, R.drawable.oh_list_checks, language[InterfaceLabel.QueueSelectTracks]) {
                            options = false
                            selection.activate(rows)
                        }
                        if (order.canToggle(index)) MenuAction(false, R.drawable.oh_shuffle,
                            language[if (order.shuffled) InterfaceLabel.RestoreOrder else InterfaceLabel.ShuffleUpcoming],
                            active = order.shuffled) {
                            options = false
                            library.toggleShuffle()
                        }
                    }
                    QueueDialogStart(television) {
                        MenuAction(television, R.drawable.oh_search, language[InterfaceLabel.FindInQueue]) { options = false; finding = true }
                    }
                    if (!television) MenuAction(false, R.drawable.oh_list_music, language[InterfaceLabel.QueueJump]) {
                        options = false
                        scope.launch { list.scrollToItem(index + prefix) }
                    }
                }
                if (!session.offlineOnly && !television) {
                    MenuAction(false, R.drawable.oh_users_round, language[InterfaceLabel.SavedJams]) { options = false; showJam = true }
                    AccountQueueButton(session, library, true, expired, { options = false }, language[InterfaceLabel.QueueServices])
                }
                if (!session.offlineOnly && tracks.isNotEmpty()) {
                    if (!television && refill == LibraryPlayer.Refill.Retry)
                        QueueRefill(library, LibraryPlayer.Refill.Retry) { options = false }
                    else if (paged && refill == null) MenuAction(television, R.drawable.oh_plus, language[InterfaceLabel.LoadMoreSongs]) {
                        options = false
                        library.loadMoreSongs(origin)
                    }
                    MenuAction(television, R.drawable.oh_list_video, if (paged || start > 0) language[InterfaceLabel.QueueLoadedPlaylist] else language[InterfaceLabel.QueueToPlaylist]) { options = false; savePlaylist(tracks) }
                }
                if (offline != null) MenuAction(television, R.drawable.oh_download, language[InterfaceLabel.QueueKeepLocal]) { options = false; confirming = true }
                previous?.let { title ->
                    MenuAction(television, R.drawable.oh_list_music, language[InterfaceLabel.RestoreQueue]) {
                        options = false
                        library.restorePrevious()
                        restored++
                    }
                    Text(title, maxLines = 1, color = muted)
                }
                if (television && !guestDJ.active && live == null && station == null && tracks.isNotEmpty()) {
                    MenuAction(true, R.drawable.oh_headphones, "Queue Mix") {
                        options = false
                        showDjPicker = true
                    }
                }
            }
        }, confirmButton = { Key(if (television) language[InterfaceLabel.Close] else language[InterfaceLabel.QueueCloseOptions]) { options = false } })

    if (confirming) offline?.let { review ->
        val result = review.result
        val resume = result.tracks[result.index]
        fun dismiss() { confirming = false; offline = null }
        AlertDialog(onDismissRequest = ::dismiss,
            title = { Text(language[InterfaceLabel.QueueKeepCount]
                .replace("{n}", result.tracks.size.toString()).replace("{total}", review.total.toString())) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(language[InterfaceLabel.QueuePauseOn].replace("{song}", resume.title) +
                    " · " + clockText(result.offsetMs), maxLines = 3)
                Text(language[InterfaceLabel.QueueUndoHint])
            } },
            confirmButton = { Key(language[InterfaceLabel.QueueKeepConfirm]) {
                if (library.keepDownloads(review)) restored++ else changed = true
                dismiss()
            } },
            dismissButton = { QueueDialogStart(television) { Key(language[InterfaceLabel.Cancel], click = ::dismiss) } })
    }
    if (changed) AlertDialog(onDismissRequest = { changed = false },
        title = { Text(language[InterfaceLabel.QueueChanged]) },
        text = { Text(language[InterfaceLabel.QueueCheckAgain]) },
        confirmButton = { QueueDialogStart(television) { Key(language[InterfaceLabel.Close]) { changed = false } } })

    val autoplay by library.preferences.autoplay.collectAsState()
    val status by library.radioStatus.collectAsState()
    val token by library.occurrence.collectAsState()
    val repeat = repeatMode(library.player)
    val message = when {
        autoplay && session.offlineOnly -> language[InterfaceLabel.AutoplayOffline]
        autoplay && repeat != Player.REPEAT_MODE_OFF -> language[InterfaceLabel.AutoplayRepeat]
        else -> status?.let { language[it.message] }
    }
    val canRetry = status?.canRetry == true && library.canAutoplayNext
    val retryFocus = remember { FocusRequester() }
    val findFocus = remember { FocusRequester() }
    if (showDjPicker) {
        val modes = availableMixModes(library, session.offlineOnly)
        AlertDialog(
            onDismissRequest = { showDjPicker = false },
            title = { Text(language[InterfaceLabel.QueueMixTitle]) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (mode in modes) {
                        val available = !session.offlineOnly || !mode.requiresNetwork
                        if (available) {
                            MenuAction(
                                television,
                                if (mode == guestDJ) R.drawable.oh_check else mode.queueIcon(),
                                mode.label(language),
                                active = mode == guestDJ
                            ) {
                                library.setGuestDJ(mode)
                                showDjPicker = false
                            }
                        } else {
                            Text(
                                mode.label(language) + " · " + language[if (mode == guestDJ) InterfaceLabel.QueueMixLocal else InterfaceLabel.QueueMixConnected],
                                Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                color = muted,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            },
            confirmButton = { Key(language[InterfaceLabel.Close]) { showDjPicker = false } }
        )
    }

    @Composable
    fun Status() {
        if (station != null && tracks.size > QueueSnapshot.STATION_LIMIT) Text(
            if (tracks.size - index > QueueSnapshot.STATION_LIMIT) language[InterfaceLabel.QueueLongStation]
            else language[InterfaceLabel.QueueStationHistory], color = muted)
        else if (tracks.size > QueueSnapshot.RESTORE_LIMIT)
            Text(language[InterfaceLabel.QueueLong], color = muted)
        if (guestDJ.active) {
            GuestDJQueueBadge(
                mode = guestDJ,
                offlineOnly = session.offlineOnly,
                television = television,
                switchClick = { showDjPicker = true },
                offClick = { library.setGuestDJ(GuestDJMode.Off) }
            )
        }
        if (station != null) StationControls(library)
        else if (television) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(language[InterfaceLabel.Autoplay])
                Text(message ?: language[InterfaceLabel.AutoplayHint], color = muted)
            }
            if (canRetry) {
                Box(Modifier.padding(end = 12.dp).focusRequester(retryFocus).focusProperties { down = findFocus }) {
                    Key(language[InterfaceLabel.RetryAutoplay]) {
                        // Retry disappears while loading. Return focus before removing it.
                        findFocus.requestFocus()
                        library.retryAutoplay(origin, token)
                    }
                }
            }
            ListeningSwitch(checked = autoplay, onCheckedChange = library::setAutoplay)
        } else {
            AutoplaySetting(library, message)
            if (canRetry) Key(language[InterfaceLabel.RetryAutoplay]) { library.retryAutoplay(origin, token) }
        }
    }
    @Composable
    fun PhoneControls() {
        if (list != null && (name != null || paged || start > 0) && short)
            Text(positionLabel, color = muted, style = MaterialTheme.typography.bodySmall)
        if (saved != null && (name != null || tracks.isNotEmpty())) {
            ActiveQueueSwitcherPill(named = name != null) { showSaved = true }
        }
        if (!finding && list == null) refill?.let { QueueRefill(library, it) }
        Status()
    }
    if (television) {
        if (!finding) refill?.let { QueueRefill(library, it) }
        Status()
    }
    if (list == null) {
        if (television) Text(language[InterfaceLabel.EmptyQueueHint], color = muted)
        else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = LocalDockInset.current + 16.dp)) {
            PhoneControls()
            Text(language[InterfaceLabel.EmptyQueueHint], color = muted)
        }
        return
    }
    var target by remember(start) { mutableStateOf<Int?>(null) }
    val requester = remember { FocusRequester() }
    fun jumpTo(position: Int) {
        scope.launch {
            list.scrollToItem(position + prefix)
            if (television) target = position
        }
    }
    if (finding) QueueFinder(tracks, index, windowStart = start, television = television, hasMore = paged, refill = refill,
        loadMore = if (session.offlineOnly) null else ({
            if (origin == library.queueID) {
                if (refill == LibraryPlayer.Refill.Retry) library.retryRefill() else library.loadMoreSongs(origin)
            }
        }), close = { finding = false }) { hit ->
        if (origin == library.queueID && hit.matches(library.queue, library.windowStart.value)) {
            finding = false
            jumpTo(hit.position)
        }
    }
    val returningToPlayer = LocalPlayerOrigin.current != null
    LaunchedEffect(restored) {
        val current = library.player.currentMediaItemIndex
        if (current in tracks.indices && (television || restored > 0)) {
            // Keep the song visible without taking focus back from the player.
            if (returningToPlayer) list.scrollToItem(current + prefix) else jumpTo(current)
        }
    }
    var editing by remember { mutableStateOf<UpcomingEdit?>(null) }
    if (television) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(positionLabel, Modifier.weight(1f), color = lime)
        Box(Modifier.focusRequester(findFocus).focusProperties { if (canRetry) up = retryFocus }) {
            Key(language[InterfaceLabel.QueueFind]) { finding = true }
        }
        ShuffleButton(library, index)
        Key(language[InterfaceLabel.QueueJump]) { jumpTo(index) }
    }
    var exact by remember(token, order, tracks, start) { mutableStateOf<UpcomingEdit?>(null) }
    fun targetAt(position: Int) = UpcomingEdit.open(position, index, token, tracks, order, wholeQueue)
    val moves = if (!television && station == null && tracks.size > 1 && order.count == tracks.size)
        remember(list, token, index, tracks, order, start) {
            RowMoves(list, prefix, tracks.indices) { from, to ->
                val edit = targetAt(from)
                if (edit != null && start == library.windowStart.value && library.stationStatus.value == null)
                    library.editQueue(edit, to)
            }
        } else null
    exact?.let { edit ->
        MoveDialog(edit.song.title, language[InterfaceLabel.QueueLoadedTitle], edit.moves.shifted(start), edit::entry, { exact = null }) { to ->
            exact = null
            if (moves != null && start == library.windowStart.value && library.stationStatus.value == null &&
                library.editQueue(edit, to)) {
                jumpTo(to)
            }
        }
    }
    SelectionViewport(selection) {
        val dock = if (selecting && !short) 0.dp else LocalDockInset.current
        val area = Modifier.weight(1f).then(moves?.surface() ?: Modifier)
            .queueReturn(returnToPlayer, list, enabled = !selecting && !inlineEditing)
        LazyColumn(area, state = list, contentPadding = PaddingValues(bottom = dock + bottomSpace)) {
            if (!television) item(key = "queue-controls") { Column { PhoneControls() } }
            itemsIndexed(tracks, key = { position, _ -> start + position }) { position, track ->
                QueueHeading(order.heading(position, index))
                val marker = moves?.marker(position) ?: Modifier
                val accent = lime
                val row = if (television || position != index) marker else marker.drawBehind {
                    drawRect(accent.copy(alpha = .14f))
                    drawRect(accent, size = Size(3.dp.toPx(), size.height))
                }
                SelectionCell(rows, position) { hold ->
                    Row(row, verticalAlignment = Alignment.CenterVertically) {
                        if (television) Text(if (position == index) "♫" else (start + position + 1).toString(),
                            Modifier.widthIn(min = 28.dp).padding(end = 6.dp), color = if (position == index) lime else muted)
                        else Box(Modifier.widthIn(min = 34.dp), contentAlignment = Alignment.Center) {
                            if (position == index) Icon(painterResource(R.drawable.oh_audio_lines), language[InterfaceLabel.NowPlaying],
                                Modifier.size(18.dp), tint = lime)
                            else Text((start + position + 1).toString(), color = lettering)
                        }
                        val focus = if (target == position) Modifier.focusRequester(requester) else Modifier
                        val editable = wholeQueue || position > index
                        val edit = { editing = targetAt(position) }
                        MusicRow(track.title, track.artist, position == index, focus,
                            hold = if (television) null else hold, queueRow = !television,
                            leading = { QueueCover(library, track, if (television) 52 else 44) }
                        ) { library.jump(position) }
                        if (target == position) LaunchedEffect(position) {
                            withFrameNanos { }
                            requester.requestFocus()
                            target = null
                        }
                        if (television) {
                            if (editable) Key(language[InterfaceLabel.EditCommand], click = edit) else Key(language[InterfaceLabel.MorePick]) { more(track) }
                        } else if (selecting) {
                            Spacer(Modifier.width(48.dp))
                        } else {
                            val entry = if (inlineEditing && editable) targetAt(position) else null
                            if (entry != null) {
                                IconButton(onClick = { if (start == library.windowStart.value) library.editQueue(entry, null) },
                                    modifier = Modifier.semantics { contentDescription = language[InterfaceLabel.QueueRemove] + " · " + track.title }) {
                                    val color = MaterialTheme.colorScheme.error
                                    Canvas(Modifier.size(18.dp)) {
                                        drawLine(color, Offset(2.dp.toPx(), center.y), Offset(size.width - 2.dp.toPx(), center.y),
                                            2.dp.toPx(), StrokeCap.Round)
                                    }
                                }
                            } else {
                                AlbumIcon(language[InterfaceLabel.QueueMoreFor].replace("{song}", track.title), R.drawable.oh_ellipsis_vertical, raised = false) {
                                    if (editable) edit() else more(track)
                                }
                            }
                            moves?.Grip(position, track.title, R.drawable.oh_menu) { exact = targetAt(position) }
                        }
                    }
                }
                if (!television) HorizontalDivider(color = muted.copy(alpha = .35f))
            }
            // Keep a failed page's retry where the user asked for more songs.
            if (!television && !finding && (refill != null || (!selecting && !inlineEditing &&
                !session.offlineOnly && !options && paged))) item(key = "queue-more") {
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    val pending = refill
                    if (pending != null) QueueRefill(library, pending)
                    else SecondaryButton(onClick = { library.loadMoreSongs(origin) }) {
                        Text(language[InterfaceLabel.LoadMoreSongs])
                    }
                }
            }
        }
    }
    if (!short && selection != null && selecting) {
        Column(Modifier.padding(bottom = LocalDockInset.current)) {
            SelectionBar(selection, session, jamLayout ?: app.otohari.core.HomeLayout.restore(), library, expired, playlist = savePlaylist)
        }
    }
    editing?.let {
        QueueEditDialog(library, it, close = { editing = null }, moved = ::jumpTo, more = more, phone = !television)
    }
}

@Composable
internal fun AutoplaySetting(library: LibraryPlayer, subtitle: String?) {
    val autoplay by library.preferences.autoplay.collectAsState()
    Surface(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp), color = panel,
        shape = RoundedCornerShape(12.dp)) {
        Row(Modifier.toggleable(autoplay, role = Role.Switch, onValueChange = library::setAutoplay)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = if (subtitle != null) 10.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(LocalLanguage.current.active[InterfaceLabel.QueueAutoplay], color = lettering)
                subtitle?.let { Text(it, color = muted, style = MaterialTheme.typography.bodySmall) }
            }
            ListeningSwitch(checked = autoplay, onCheckedChange = null)
        }
    }
}

@Composable
internal fun QueueEditDialog(library: LibraryPlayer, edit: UpcomingEdit, close: () -> Unit,
                             moved: (Int) -> Unit = {}, more: ((Track) -> Unit)? = null, phone: Boolean = false) {
    val token by library.occurrence.collectAsState()
    val order by library.upcoming.collectAsState()
    val start by library.windowStart.collectAsState()
    // A position typed before a page rollover must never target another occurrence.
    val openedAt = remember(edit) { start }
    val language = LocalLanguage.current.active
    fun current() = openedAt == library.windowStart.value &&
        edit.matches(library.player.currentMediaItemIndex, library.occurrence.value, library.queue, library.upcoming.value) &&
        (more != null || library.stationStatus.value == null && edit.position in upcomingPositions(
            library.player.currentMediaItemIndex, library.queue.size, library.player.repeatMode, library.sleep.remainingTracks.value))
    LaunchedEffect(edit, token, order, start) { if (!current()) close() }
    fun move(to: Int, prioritize: Boolean = false) {
        if (current() && library.editQueue(edit, to, prioritize)) moved(to)
        close()
    }
    var positioning by remember(edit) { mutableStateOf(false) }
    if (positioning) {
        MoveDialog(edit.song.title, language[InterfaceLabel.QueueLoadedTitle], edit.moves.shifted(start), edit::entry, close) { move(it) }
        return
    }
    AlertDialog(onDismissRequest = close, title = { Text(edit.song.title, maxLines = 1) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                edit.playNext?.let { MenuAction(!phone, R.drawable.oh_skip_forward, language[InterfaceLabel.AlbumNext]) { move(it, true) } }
                edit.afterPicks?.let { MenuAction(!phone, R.drawable.oh_list_start, language[InterfaceLabel.AddToUpNext]) { move(it, true) } }
                edit.up?.let { MenuAction(!phone, R.drawable.oh_list_start, language[InterfaceLabel.MoveUp]) { move(it) } }
                edit.down?.let { MenuAction(!phone, R.drawable.oh_chevron_down, language[InterfaceLabel.MoveDown]) { move(it) } }
                if (edit.moves.first < edit.moves.last) MenuAction(!phone, R.drawable.oh_arrow_down_up, language[InterfaceLabel.QueueMoveTo]) { positioning = true }
                if (more != null) MenuAction(!phone, R.drawable.oh_eighth_note, language[InterfaceLabel.QueueDetails]) { close(); more(edit.song) }
                TextButton(onClick = {
                    if (current() && library.editQueue(edit, null) && library.queue.isNotEmpty())
                        moved(minOf(edit.position, library.queue.lastIndex))
                    close()
                }) { Text(language[InterfaceLabel.QueueRemove], color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { Key(language[InterfaceLabel.Cancel], click = close) })
}

// Put focus on a safe action when a new dialog opens. A second press
// of the remote's center key must never confirm the queue replacement.
@Composable
private fun QueueDialogStart(television: Boolean, content: @Composable () -> Unit) {
    if (!television) return content()
    val initial = remember { FocusRequester() }
    Box(Modifier.focusRequester(initial)) { content() }
    LaunchedEffect(initial) {
        withFrameNanos { }
        initial.requestFocus()
    }
}

internal fun GuestDJMode.queueIcon(): Int = when (this) {
    GuestDJMode.Off -> R.drawable.oh_minus
    GuestDJMode.Twofer -> R.drawable.oh_repeat
    GuestDJMode.Stretch -> R.drawable.oh_audio_lines
    GuestDJMode.DeepCuts -> R.drawable.oh_compass
    GuestDJMode.ArtistMix -> R.drawable.oh_users_round
    GuestDJMode.OfflineLocal -> R.drawable.oh_download
    GuestDJMode.Bridge -> R.drawable.oh_list_music
    GuestDJMode.Freeze -> R.drawable.oh_pin
    GuestDJMode.Scout -> R.drawable.oh_radio
}

@Composable
private fun GuestDJQueueBadge(
    mode: GuestDJMode,
    offlineOnly: Boolean,
    television: Boolean,
    switchClick: () -> Unit,
    offClick: () -> Unit
) {
    val language = LocalLanguage.current.active
    val label = mode.label(language)
    if (television) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Key(language[InterfaceLabel.QueueMixTitle] + " · " + label, selected = true, click = switchClick)
            Key(language[InterfaceLabel.QueueMixStop], click = offClick)
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            onClick = switchClick,
            color = actionFill,
            contentColor = actionInk,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.weight(1f, fill = false).heightIn(min = 48.dp)
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(16.dp), tint = actionInk)
                Text(
                    if (offlineOnly && mode.requiresNetwork) label + " · " + language[InterfaceLabel.AppOffline] else label,
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                Icon(painterResource(R.drawable.oh_chevron_down), language[InterfaceLabel.QueueMixSwitch],
                    Modifier.size(14.dp), tint = actionInk)
            }
        }
        PhoneIcon(language[InterfaceLabel.QueueMixStop], R.drawable.oh_x, offClick)
    }
}

@Composable
private fun ActiveQueueSwitcherPill(named: Boolean, onClick: () -> Unit) {
    val language = LocalLanguage.current.active
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            onClick = onClick,
            color = if (named) lime.copy(alpha = 0.14f) else phoneRaised,
            contentColor = lettering,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(
                1.dp,
                if (named) lime.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (named) {
                    val activeColor = lime
                    Canvas(Modifier.size(10.dp)) {
                        drawCircle(activeColor.copy(alpha = 0.28f))
                        drawCircle(activeColor, radius = 3.dp.toPx())
                    }
                } else {
                    Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(15.dp), tint = muted)
                }
                Text(
                    language[if (named) InterfaceLabel.QueueNamedActive else InterfaceLabel.QueueSwitchOrSave],
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (named) FontWeight.SemiBold else FontWeight.Medium,
                    color = lettering
                )
                Icon(
                    painterResource(R.drawable.oh_chevron_down),
                    null,
                    Modifier.size(14.dp),
                    tint = if (named) lime else muted
                )
            }
        }
    }
}
