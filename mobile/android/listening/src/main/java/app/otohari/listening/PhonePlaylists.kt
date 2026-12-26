package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private fun playlistFilterName(shelf: String?) = when (shelf) {
    null -> "All playlists"
    "Playlists" -> "Regular playlists"
    else -> shelf
}

@Composable
internal fun PhonePlaylistBar(count: Int, grid: Boolean, descending: Boolean, search: String, change: (String) -> Unit,
                              shelves: List<String>, shelf: String?, chooseShelf: (String?) -> Unit,
                              submit: () -> Unit, clear: () -> Unit, sort: () -> Unit, view: () -> Unit,
                              create: () -> Unit, mix: () -> Unit, columns: Int, resize: (Int) -> Unit,
                              importFile: (@Composable (Boolean) -> Unit)?) {
    var searching by remember { mutableStateOf(search.isNotEmpty()) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        val compact = maxWidth < (300 * androidx.compose.ui.platform.LocalDensity.current.fontScale).dp
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton(onClick = create, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
                Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp))
                Text("New playlist", Modifier.padding(start = 4.dp))
            }
            importFile?.invoke(compact)
            Box {
                var menu by remember { mutableStateOf(false) }
                AlbumIcon("More playlist options", R.drawable.oh_ellipsis_vertical, raised = false) { menu = true }
                ListeningMenu(menu, onDismissRequest = { menu = false }) {
                    Text("Playlists", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = lime, style = MaterialTheme.typography.titleSmall)
                    DropdownMenuItem(text = { Text("Mix Builder") },
                        leadingIcon = { Icon(painterResource(R.drawable.oh_blend), null) },
                        onClick = { menu = false; mix() })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(if (grid) "List view" else "Grid view") },
                        leadingIcon = { Icon(painterResource(if (grid) R.drawable.oh_list else R.drawable.oh_layout_grid), null) },
                        onClick = { menu = false; view() })
                    if (grid) GridColumnSetting(columns) { count -> menu = false; resize(count) }
                }
            }
        }
    }
    HorizontalDivider(color = muted.copy(alpha = .35f))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            TextButton(onClick = sort, contentPadding = PaddingValues(0.dp)) {
                Text(if (descending) "Title ↓" else "Title ↑", color = muted)
            }
        }
        Box {
            var menu by remember { mutableStateOf(false) }
            AlbumIcon("Filter playlists", R.drawable.oh_filter, raised = false, active = shelf != null) { menu = true }
            ListeningMenu(menu, onDismissRequest = { menu = false }) {
                for (name in listOf(null) + shelves.sorted()) DropdownMenuItem(text = { Text(playlistFilterName(name)) },
                    leadingIcon = { if (name == shelf) Icon(painterResource(R.drawable.oh_check), null) },
                    onClick = { menu = false; chooseShelf(name) })
            }
        }
        AlbumIcon(if (searching) "Close search" else "Search playlists",
            if (searching) R.drawable.oh_x else R.drawable.oh_search, raised = false) {
            searching = !searching
            if (!searching) clear()
        }
    }
    if (shelf != null) TextButton(onClick = { chooseShelf(null) }) {
        Icon(painterResource(R.drawable.oh_x), "Clear filter", Modifier.size(18.dp))
        Text(playlistFilterName(shelf), Modifier.padding(start = 6.dp))
    }
    if (searching) Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(search, change, singleLine = true, modifier = Modifier.weight(1f),
            placeholder = { Text("Search playlists") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }))
        PhoneIcon("Search", R.drawable.oh_search, submit)
    }
    Text(if (count == 1) "1 item" else "$count items", Modifier.padding(bottom = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = muted)
}

// Stable jacket for a playlist that has neither a local cover nor any album tiles.
@Composable
private fun PlaylistLandscape(id: String) {
    val hue = (id.hashCode().toLong() and 0xffffffffL).rem(360).toFloat()
    Canvas(Modifier.fillMaxSize()) {
        val side = size.width
        drawRect(Brush.verticalGradient(listOf(Color.hsv(hue, .56f, .42f), Color.hsv((hue + 55) % 360, .55f, .96f))))
        drawCircle(Color(0xffffdfa3), .17f * side, Offset(side * .35f, side * .37f))
        repeat(5) { layer ->
            val y = (.54f + .09f * layer) * side
            val wave = Path().apply {
                moveTo(0f, y)
                cubicTo(.25f * side, y, .22f * side, y - .32f * side, .62f * side, y - .04f * side)
                cubicTo(.81f * side, y + .10f * side, .84f * side, y - .08f * side, side, y - .12f * side)
                lineTo(side, side)
                lineTo(0f, side)
                close()
            }
            drawPath(wave, Color.hsv(hue, .5f, .51f - layer * .097f))
        }
    }
}

@Composable
private fun PlaylistJacket(session: DroppedNeedle.Session, pin: Pin, parts: List<String>, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(12.dp))) {
        CollectionCover(session, parts, Modifier.fillMaxSize(), pin = pin, placeholder = { PlaylistLandscape(pin.key) })
    }
}

private class PlaylistPlay(val pin: Pin, val shuffle: Boolean, val request: LibraryPlayer.PlayRequest)

// Keep the request alive when the tapped card scrolls out of composition.
@Composable
internal fun playlistPlayer(session: DroppedNeedle.Session, layout: HomeLayout, player: LibraryPlayer,
                            expired: () -> Unit): (Pin, Boolean) -> Unit {
    var pending by remember(session) { mutableStateOf<PlaylistPlay?>(null) }
    var problem by remember(session) { mutableStateOf<String?>(null) }
    LaunchedEffect(pending) {
        val play = pending ?: return@LaunchedEffect
        try {
            val selection = CollectionSelection.from(listOf(Pick(play.pin, "")), play.pin) ?: return@LaunchedEffect
            val songs = selection.review(session, layout).selected()
            ensureActive()
            if (pending !== play || !player.acceptPlay(play.request)) return@LaunchedEffect
            if (play.shuffle) player.playShuffled(songs) else player.play(songs, 0)
        } catch (error: CancellationException) { throw error }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) {
              if (pending === play && player.acceptPlay(play.request))
                  problem = "Couldn’t play “" + play.pin.title + "”. Open the playlist to check its tracks."
          } finally { if (pending === play) pending = null }
    }
    problem?.let { message ->
        AlertDialog(onDismissRequest = { problem = null }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { problem = null }) { Text("Close") } })
    }
    return { pin, shuffle -> pending = PlaylistPlay(pin, shuffle, player.requestPlay()) }
}

@Composable
internal fun PhonePlaylistCard(session: DroppedNeedle.Session, home: HomeModel, pick: Pick, grid: Boolean,
                               compact: Boolean = false, select: (() -> Unit)?, manage: () -> Unit,
                               play: ((Pin, Boolean) -> Unit)?, open: () -> Unit) {
    val pin = pick.pin
    val parts = pick.art.parts.ifEmpty { home.gallery.art(pin.key).parts }
    val tap = Modifier.combinedClickable(role = Role.Button, onClick = open, onLongClick = select,
        onLongClickLabel = if (select != null) "Select music" else null)
    @Composable fun controls() {
        if (!pin.hasCoverEditor && !home.canPin && play == null) return
        var expanded by remember(pin.key) { mutableStateOf(false) }
        Box {
            PhoneIcon("Manage " + pin.title, R.drawable.oh_ellipsis_vertical) { expanded = true }
            ListeningMenu(expanded, { expanded = false }) {
                if (play != null && pin.selectableCollection) {
                    DropdownMenuItem(text = { Text("Play") }, leadingIcon = { Icon(painterResource(R.drawable.oh_play), null) },
                        onClick = { expanded = false; play(pin, false) })
                    DropdownMenuItem(text = { Text("Shuffle") }, leadingIcon = { Icon(painterResource(R.drawable.oh_shuffle), null) },
                        onClick = { expanded = false; play(pin, true) })
                }
                if (pin.hasCoverEditor) DropdownMenuItem(text = { Text(if (pin.kind == Kind.Playlist) "Open playlist" else "Edit smart playlist") },
                    leadingIcon = { Icon(painterResource(if (pin.kind == Kind.Playlist) R.drawable.oh_list_music else R.drawable.oh_pencil), null) },
                    onClick = { expanded = false; if (pin.kind == Kind.Playlist) open() else manage() })
                PinButton(pin, home) { label, action ->
                    DropdownMenuItem(text = { Text(label) },
                        leadingIcon = { Icon(painterResource(R.drawable.oh_pin), null) },
                        onClick = { expanded = false; action() })
                }
            }
        }
    }
    @Composable fun label() {
        Text(pin.title, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val language = LocalLanguage.current.active
        val subtitle = when (pin.kind) {
            Kind.Smart -> language[InterfaceLabel.SmartList] + " · DN"
            Kind.LocalSmart -> language[InterfaceLabel.PinDeviceList]
            else -> {
                val detail = pick.playlistTrackCount?.let { if (it == 1) "1 track" else "$it tracks" } ?: pick.subtitle
                if (pick.shelf == "Generated playlists") "Generated · $detail" else detail
            }
        }
        Text(subtitle, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (grid) Box(Modifier.fillMaxWidth().padding(bottom = if (compact) 5.dp else 14.dp)) {
        Column(tap) {
            PlaylistJacket(session, pin, parts, Modifier.fillMaxWidth().aspectRatio(1f))
            Spacer(Modifier.height(if (compact) 1.dp else 5.dp))
            label()
        }
        Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.BottomEnd) { controls() }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 2.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).then(tap), verticalAlignment = Alignment.CenterVertically) {
                PlaylistJacket(session, pin, parts, Modifier.size(if (compact) 48.dp else 56.dp))
                Column(Modifier.padding(horizontal = 8.dp)) { label() }
            }
            controls()
        }
        HorizontalDivider(color = muted.copy(alpha = .35f))
    }
}

internal enum class PlaylistAvailability(val label: String) {
    All("All tracks"), Saved("Available offline"), Online("Online only")
}

@Composable
internal fun PhonePlaylistActions(total: Int, hasMatches: Boolean, loaded: Boolean, saved: Int?, availability: PlaylistAvailability,
                                 filter: (PlaylistAvailability) -> Unit, shuffleControl: ShuffleControl, play: () -> Unit,
                                 shuffle: () -> Unit, refresh: (() -> Unit)?, refreshing: Boolean, more: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val count = when {
        loaded -> if (total == 1) "1 track loaded" else "$total tracks loaded"
        total == 1 -> "1 playable track in DN"
        else -> "$total playable tracks in DN"
    }
    if (total > 0) Text(count + (saved?.let { " · $it available offline" } ?: ""),
        style = MaterialTheme.typography.bodyMedium, color = muted)
    if (saved != null && total > 0) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Track availability", Modifier.weight(1f), color = muted, style = MaterialTheme.typography.bodyMedium)
        Box {
            SecondaryButton(onClick = { expanded = true }, shape = RoundedCornerShape(12.dp)) {
                Text(availability.label, color = lettering)
                Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.padding(start = 8.dp).size(16.dp))
            }
            ListeningMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                for (choice in PlaylistAvailability.entries) DropdownMenuItem(text = { Text(choice.label) },
                    onClick = { expanded = false; filter(choice) })
            }
        }
    }
    PlaylistTransport(total, hasMatches, shuffleControl, play, shuffle, refresh, refreshing, more)
    if (total > 0 && !hasMatches) Text("No matching tracks.", color = muted)
}

@Composable
internal fun PlaylistTransport(total: Int, hasMatches: Boolean, shuffleControl: ShuffleControl, play: () -> Unit,
                              shuffle: () -> Unit, refresh: (() -> Unit)?, refreshing: Boolean, more: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        if (total > 0) PrimaryButton(onClick = play, enabled = hasMatches, contentPadding = padding) {
            Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
            Text(LocalLanguage.current.active[InterfaceLabel.Play], Modifier.padding(start = 4.dp))
        }
        Spacer(Modifier.width(8.dp))
        if (total > 0) SecondaryButton(onClick = shuffle, enabled = hasMatches || shuffleControl == ShuffleControl.Cancel,
            colors = ButtonDefaults.outlinedButtonColors(containerColor = panel, contentColor = lettering),
            shape = RoundedCornerShape(12.dp), contentPadding = padding) {
            Icon(painterResource(shuffleControl.icon), null, Modifier.size(18.dp))
            Text(LocalLanguage.current.active[shuffleControl.label], Modifier.padding(start = 4.dp))
        }
        Spacer(Modifier.weight(1f))
        if (refresh != null) AlbumIcon(LocalLanguage.current.active[if (refreshing) InterfaceLabel.DiscoverRefresh else InterfaceLabel.HomeRefreshMatches], R.drawable.oh_refresh_cw) {
            if (!refreshing) refresh()
        }
        AlbumIcon(LocalLanguage.current.active[InterfaceLabel.MorePick], R.drawable.oh_ellipsis_vertical, click = more)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhonePlaylistSheet(close: () -> Unit, rows: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, containerColor = panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
            Text("Playlist actions", Modifier.padding(vertical = 12.dp), color = lettering,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            rows()
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.End) {
            Key("Close", click = close)
        }
    }
}

@Composable
internal fun PhonePlaylistTrack(track: Track, index: Int, current: Boolean, downloaded: Boolean?, rating: Int? = null,
                                player: LibraryPlayer? = null, cacheOnly: Boolean = false,
                                play: () -> Unit, select: (() -> Unit)? = null, more: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).semantics { selected = current }.combinedClickable(role = Role.Button, onClick = play, onLongClick = select,
            onLongClickLabel = "Select tracks").padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((index + 1).toString(), Modifier.widthIn(min = 38.dp).padding(horizontal = 6.dp), color = muted)
            if (player != null) {
                QueueCover(player, track, 44, cacheOnly = cacheOnly)
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(track.title, color = if (current) lime else lettering, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, color = muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (rating != null && rating in 1..5) Text("★".repeat(rating), color = lime, style = MaterialTheme.typography.bodySmall)
                if (downloaded != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(if (downloaded) R.drawable.oh_download else R.drawable.oh_wifi), null, Modifier.size(14.dp), tint = muted)
                    Text(if (downloaded) "Available offline" else "Online only", Modifier.padding(start = 4.dp),
                        color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            track.durationSeconds?.let { Text(clockText((it * 1000).toLong()), Modifier.padding(start = 4.dp), color = muted,
                style = MaterialTheme.typography.bodyMedium) }
            if (current) Icon(painterResource(R.drawable.oh_audio_lines),
                "Now playing", Modifier.padding(start = 9.dp).size(15.dp), tint = lime)
        }
        if (more != null) AlbumIcon("More for " + track.title, R.drawable.oh_ellipsis_vertical, raised = false, click = more)
    }
    HorizontalDivider(color = muted.copy(alpha = .35f))
}

@Composable
internal fun PhonePlaylistTitle(session: DroppedNeedle.Session, home: HomeModel, pin: Pin, backTitle: String = "", back: (() -> Unit)? = null,
                                mix: DailyMix? = null, rename: (() -> Unit)? = null,
                                artwork: (@Composable () -> Unit)? = null) {
    if (back != null) TextButton(onClick = back, contentPadding = PaddingValues(horizontal = 0.dp)) {
        Icon(painterResource(R.drawable.oh_arrow_left), null, Modifier.size(17.dp), tint = lime)
        Text(backTitle, Modifier.padding(start = 8.dp), color = lime, fontWeight = FontWeight.SemiBold)
    }
    Row(Modifier.padding(top = 6.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        val parts = mix?.art?.parts?.ifEmpty { null } ?: home.gallery.art(pin.key).parts
        Box(Modifier.size(if (artwork == null) 60.dp else 72.dp), contentAlignment = Alignment.BottomEnd) {
            if (pin.kind == Kind.Radio) CollectionCover(session, parts, Modifier.fillMaxSize(), pin = pin)
            else PlaylistJacket(session, pin, parts, Modifier.fillMaxSize())
            artwork?.invoke()
        }
        Column(Modifier.weight(1f, fill = rename == null).padding(start = 12.dp)) {
            Text(pin.title, color = lime, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (pin.kind == Kind.Radio) Text(pin.caption(LocalLanguage.current.active), color = muted,
                style = MaterialTheme.typography.bodyMedium)
        }
        if (rename != null) AlbumIcon("Rename playlist", R.drawable.oh_pencil, raised = false, click = rename)
        if ((pin.kind == Kind.Mix || pin.kind == Kind.Radio) && home.canPin) {
            val pinned = pin in home.layout
            val label = if (pin.kind == Kind.Radio) {
                if (pinned) InterfaceLabel.UnpinStation else InterfaceLabel.PinStation
            } else if (pinned) InterfaceLabel.UnpinHome else InterfaceLabel.PinHome
            AlbumIcon(LocalLanguage.current.active[label], R.drawable.oh_pin, active = pinned) {
                home.toggle(pin)
            }
        }
    }
}

@Composable
internal fun PhoneRadioControls(total: Int, shuffleControl: ShuffleControl, start: () -> Unit,
                                refresh: () -> Unit, play: () -> Unit, shuffle: () -> Unit, more: () -> Unit) {
    val language = LocalLanguage.current.active
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (total > 0) Box(Modifier.weight(1f)) {
            PrimaryButton(onClick = start, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                Icon(painterResource(R.drawable.oh_radio), null, Modifier.size(20.dp))
                Text(language[InterfaceLabel.ExploreStationStart], Modifier.padding(start = 8.dp))
            }
        }
        if (total > 0) AlbumIcon(language[InterfaceLabel.MixRadioNew], R.drawable.oh_refresh_cw, click = refresh)
        else SecondaryButton(onClick = refresh) { Text(language[InterfaceLabel.MixRadioNew]) }
    }
    if (total == 0) {
        Text(language[InterfaceLabel.ExploreStationEmpty], color = muted)
        return
    }
    Text(language[InterfaceLabel.RadioInfo], Modifier.padding(vertical = 10.dp),
        color = muted, style = MaterialTheme.typography.bodyMedium)
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val count = if (total == 1) InterfaceLabel.QueueOneTrack else InterfaceLabel.QueueManyTracks
        Text(language[count].replace("{n}", total.toString()), Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Bold)
        AlbumIcon(language[InterfaceLabel.RadioPlayOnce], R.drawable.oh_play, click = play)
        AlbumIcon(language[shuffleControl.label], shuffleControl.icon, click = shuffle)
        AlbumIcon(language[InterfaceLabel.MorePick], R.drawable.oh_ellipsis_vertical, click = more)
    }
}
