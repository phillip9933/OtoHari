package app.otohari.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.home.LibraryGridColumns
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun LibraryCategoryHeader(tab: Destination, saved: Boolean, back: () -> Unit, choose: (Destination) -> Unit,
                                   queue: () -> Unit, settings: () -> Unit, downloads: () -> Unit, year: () -> Unit) {
    val language = LocalLanguage.current.active
    fun title(item: Destination) = LibraryBlock.entries.firstOrNull { it.destination == item }
        ?.let { language[it.heading] } ?: if (item == Destination.All) language[InterfaceLabel.SavedAll] else item.name
    var open by remember(tab) { mutableStateOf(false) }
    val icon = when (tab) {
        Destination.Artists -> R.drawable.oh_users_round
        Destination.Albums -> R.drawable.oh_disc_3
        Destination.Genres -> R.drawable.oh_tags
        Destination.Playlists -> R.drawable.oh_list_music
        Destination.Favorites -> R.drawable.oh_heart
        else -> R.drawable.oh_eighth_note
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_chevron_left, raised = false, click = back)
        Box(Modifier.weight(1f)) {
            Row(Modifier.heightIn(min = 48.dp).clickable(onClickLabel = language[InterfaceLabel.SortCategory], role = Role.Button) { open = true },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(icon), null, Modifier.size(24.dp), tint = lettering)
                Text(title(tab), color = lime, fontSize = 28.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = (-1).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ListeningMenu(open, { open = false }) {
                for (item in Destination.library) if (item != tab)
                    DropdownMenuItem(text = { Text(title(item)) }, onClick = { open = false; choose(item) })
                if (saved) {
                    DropdownMenuItem(text = { Text(language[InterfaceLabel.Downloads]) }, onClick = { open = false; choose(Destination.Downloads) })
                    DropdownMenuItem(text = { Text(language[InterfaceLabel.SearchDownloads]) }, onClick = { open = false; downloads() })
                }
                DropdownMenuItem(text = { Text(language[InterfaceLabel.DiscoverYear]) }, onClick = { open = false; year() })
                DropdownMenuItem(text = { Text(language[InterfaceLabel.PlayQueue]) }, onClick = { open = false; queue() })
            }
        }
        PhoneIcon(LocalLanguage.current.active[InterfaceLabel.Settings], R.drawable.oh_menu, settings)
    }
}

@Composable
private fun categoryLabelLines() = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f) 2 else 1

internal enum class ShuffleControl(val label: InterfaceLabel, val icon: Int) {
    Start(InterfaceLabel.Shuffle, R.drawable.oh_shuffle),
    Cancel(InterfaceLabel.HomeShuffleCancel, R.drawable.oh_x),
    Retry(InterfaceLabel.HomeShuffleRetry, R.drawable.oh_refresh_cw)
}

internal enum class CategoryPanel { Filters, Sort, Search, Options }
internal enum class CategoryAction(val label: String, val icon: Int) {
    Play("Play", R.drawable.oh_play_filled), Shuffle("Shuffle", R.drawable.oh_shuffle),
    ShuffleAlbums("Shuffle albums", R.drawable.oh_disc_3),
    Next("Play next", R.drawable.oh_list_start), End("Add to queue", R.drawable.oh_list_end)
}

@Composable
internal fun CategoryToolbar(source: BrowseSource, count: Int, hasMore: Boolean, shuffleControl: ShuffleControl,
                             grid: Boolean, columns: Int, resize: (Int) -> Unit, toggleGrid: () -> Unit,
                             reverse: () -> Unit, panel: CategoryPanel?, toggle: (CategoryPanel) -> Unit,
                             genreMinimum: Int, filterGenres: (Int) -> Unit, act: (CategoryAction) -> Unit) {
    val tab = source.destination
    val filtered = source.hasLibraryFilters || source.account != null || tab == Destination.Artists && source.artistScope != ArtistScope.Albums
    val language = LocalLanguage.current.active
    val sort = source.librarySort.title(language)
    var options by remember(source) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PrimaryButton(onClick = { act(CategoryAction.Play) }, enabled = count > 0, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 8.dp)) {
            Icon(painterResource(CategoryAction.Play.icon), null, Modifier.size(18.dp))
            Text(LocalLanguage.current.active[InterfaceLabel.Play], Modifier.padding(start = 6.dp))
        }
        val shuffleLabel = LocalLanguage.current.active[shuffleControl.label]
        FilledIconButton(onClick = { act(CategoryAction.Shuffle) }, enabled = count > 0 || shuffleControl == ShuffleControl.Cancel,
            modifier = Modifier.size(48.dp).semantics { text = AnnotatedString(shuffleLabel) },
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = phoneRaised,
                contentColor = lettering)) {
            Icon(painterResource(shuffleControl.icon), null, Modifier.size(22.dp))
        }
        if (tab == Destination.Genres) {
            var expanded by remember { mutableStateOf(false) }
            Box {
                AlbumIcon("Filter genres", R.drawable.oh_filter, active = genreMinimum > 0) { expanded = true }
                ListeningMenu(expanded, { expanded = false }) {
                    Text("Minimum track count", Modifier.padding(12.dp), color = muted)
                    for (value in listOf(0, 2, 5, 10, 25, 50, 100)) {
                        DropdownMenuItem(text = { Text(if (value == 0) "Any track count" else "$value+ tracks") },
                            trailingIcon = {
                                if (genreMinimum == value) Icon(painterResource(R.drawable.oh_check), "Selected", tint = lime)
                            }, onClick = { expanded = false; filterGenres(value) })
                    }
                }
            }
        } else if (source.supportsAccountFilter) {
            AlbumIcon(if (filtered) "Filtered · Edit" else "Filter and sort", R.drawable.oh_filter,
                active = filtered || panel == CategoryPanel.Filters) { toggle(CategoryPanel.Filters) }
        }
        Box {
            AlbumIcon("More options", R.drawable.oh_ellipsis_vertical, raised = false, active = options || panel == CategoryPanel.Options) {
                options = true
            }
            ListeningMenu(options, { options = false }) {
                Text(tab.name, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = lime,
                    style = MaterialTheme.typography.titleSmall)
                if (tab == Destination.Albums) {
                    DropdownMenuItem(text = { Text(CategoryAction.ShuffleAlbums.label) }, enabled = count > 0,
                        leadingIcon = { Icon(painterResource(CategoryAction.ShuffleAlbums.icon), null, Modifier.size(20.dp)) },
                        onClick = { options = false; act(CategoryAction.ShuffleAlbums) })
                }
                for (action in listOf(CategoryAction.Next, CategoryAction.End)) {
                    DropdownMenuItem(text = { Text(action.label) }, enabled = count > 0,
                        leadingIcon = { Icon(painterResource(action.icon), null, Modifier.size(20.dp)) },
                        onClick = { options = false; act(action) })
                }
                if (source.filterable) DropdownMenuItem(
                    text = { Text(if (panel == CategoryPanel.Options) "Close track tools" else "Track tools") },
                    leadingIcon = { Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(20.dp)) },
                    onClick = { options = false; toggle(CategoryPanel.Options) })
                if (tab != Destination.Genres) {
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(if (grid) "List view" else "Grid view") },
                        leadingIcon = { Icon(painterResource(if (grid) R.drawable.oh_list else R.drawable.oh_grid_2x2),
                            null, Modifier.size(20.dp)) }, onClick = { options = false; toggleGrid() })
                    if (grid) GridColumnSetting(columns) { options = false; resize(it) }
                }
            }
        }
    }
    HorizontalDivider(color = muted.copy(alpha = .4f))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(sort, Modifier.weight(1f).clickable(onClickLabel = language[InterfaceLabel.SortReverse], role = Role.Button, onClick = reverse)
            .padding(vertical = 14.dp), color = muted, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        AlbumIcon(language[InterfaceLabel.SortMenu], R.drawable.oh_arrow_down_up, false, panel == CategoryPanel.Sort) { toggle(CategoryPanel.Sort) }
        AlbumIcon(language[InterfaceLabel.Search], R.drawable.oh_search, false, panel == CategoryPanel.Search || source.query.isNotBlank()) { toggle(CategoryPanel.Search) }
    }
    val summary = language[when {
        tab == Destination.Favorites && hasMore -> if (count == 1) InterfaceLabel.SortLoadedTrack else InterfaceLabel.SortLoadedTracks
        tab == Destination.Favorites -> if (count == 1) InterfaceLabel.QueueOneTrack else InterfaceLabel.QueueManyTracks
        hasMore -> InterfaceLabel.SortLoaded
        count == 1 -> InterfaceLabel.SortItem
        else -> InterfaceLabel.SortItems
    }].replace("{n}", count.toString())
    Text(when {
        genreMinimum > 0 && tab == Destination.Genres -> summary + " · " + language[InterfaceLabel.QueueManyTracks].replace("{n}", "$genreMinimum+")
        filtered -> summary + " · " + language[InterfaceLabel.SortFiltered]
        else -> summary
    }, Modifier.padding(bottom = 8.dp), color = muted, fontSize = 14.sp)
}

@Composable
internal fun EmptyFavorites(filtered: Boolean, reset: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.oh_heart), null, Modifier.size(36.dp), tint = lime)
        Text(if (filtered) "No matching favorites" else "No favorites yet", color = lettering,
            style = MaterialTheme.typography.titleMedium)
        if (filtered) TextButton(onClick = reset) { Text("Show all favorites") }
        else Text("Tap the heart on a song to save it here.", color = muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun GridColumnSetting(columns: Int, resize: (Int) -> Unit) {
    Box(Modifier.width(216.dp).padding(horizontal = 14.dp, vertical = 4.dp)) {
        LibraryGridColumns(columns, LocalLanguage.current.active, resize)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategorySortOptions(source: BrowseSource, serverPlaysAvailable: Boolean, select: (LibrarySort) -> Unit) {
    val choices = source.sortChoices(serverPlaysAvailable)
    val current = source.librarySort
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (field in choices) {
            val active = current.field == field
            FilterChip(selected = active, onClick = { select(if (active) current.reversed else LibrarySort(field)) },
                label = { Text(LocalLanguage.current.active[field.heading]) }, border = null, colors = phoneChipColors())
        }
    }
    if (LibraryField.Plays in choices) {
        Text("Server plays include everyone’s listens on this server.", Modifier.padding(bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

// Resolve every loaded collection before mutating the queue. The snapshot and request are cancelled on navigation.
@Composable
internal fun CategoryBatch(action: CategoryAction, selection: CollectionSelection, session: DroppedNeedle.Session,
                          layout: HomeLayout, library: LibraryPlayer, expired: () -> Unit, close: () -> Unit) {
    var pending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    if (pending) LaunchedEffect(action, selection) {
        val play = if (action == CategoryAction.Play || action == CategoryAction.Shuffle || action == CategoryAction.ShuffleAlbums) library.requestPlay() else null
        try {
            val target = if (action == CategoryAction.ShuffleAlbums) selection.shuffledAll() else selection.all()
            val songs = target.review(session, layout).rows
            ensureActive()
            if (play == null || library.acceptPlay(play)) when (action) {
                CategoryAction.Play, CategoryAction.ShuffleAlbums -> library.play(songs, 0)
                CategoryAction.Shuffle -> library.playShuffled(songs)
                CategoryAction.Next -> library.enqueue(songs, QueuePlacement.Next)
                CategoryAction.End -> library.enqueue(songs, QueuePlacement.End)
            }
            close()
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { close(); expired() }
          catch (_: EmptyCollection) { failure = "One of these collections is empty. Select fewer items." }
          catch (_: CollectionLimit) { failure = "Too much music. Select fewer items." }
          catch (_: Exception) { failure = "Couldn’t load these tracks. Try again." }
        pending = false
    }
    AlertDialog(onDismissRequest = close,
        title = { Text(action.label) },
        text = { Text(failure ?: if (pending) "Preparing tracks…" else if (action == CategoryAction.ShuffleAlbums)
            "Shuffle the loaded albums (${selection.rows.size}) and play each album in track order?" else
            "Use all tracks from the loaded items (${selection.rows.size})? Repeated tracks are kept.") },
        confirmButton = { if (!pending) TextButton(onClick = { failure = null; pending = true }) { Text(action.label) } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
internal fun CategoryCollection(account: DroppedNeedle.Session, pick: Pick, grid: Boolean, home: HomeModel, compact: Boolean = false,
                                hold: () -> Unit, open: () -> Unit) {
    val pin = pick.pin
    val artist = pin.takeIf { it.kind == Kind.Artist }
    val press = Modifier.combinedClickable(role = Role.Button, onClick = open, onLongClick = hold, onLongClickLabel = "Select music")
    val menu: @Composable () -> Unit = {
        var expanded by remember(pin.key) { mutableStateOf(false) }
        if (home.canPin) Box {
            AlbumIcon("More for " + pin.title, R.drawable.oh_ellipsis_vertical, raised = grid) { expanded = true }
            ListeningMenu(expanded, { expanded = false }) {
                PinButton(pin, home) { label, click ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; click() })
                }
            }
        }
    }
    if (grid) {
        Box(Modifier.fillMaxWidth().padding(bottom = if (compact) 4.dp else 12.dp)) {
            Column(press) {
                Cover(account, pin.id, Modifier.fillMaxWidth().aspectRatio(1f), artist = artist, group = pin.seed?.album)
                Text(pin.title, Modifier.padding(start = 3.dp, top = if (compact) 0.dp else 4.dp), color = lettering,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (artist == null || pick.serverPlays != null) Text(pick.subtitle, Modifier.padding(start = 3.dp),
                    color = muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.align(Alignment.TopEnd)) { menu() }
        }
    } else Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (pin.kind == Kind.Genre) {
            Row(Modifier.weight(1f).then(press).heightIn(min = if (compact) 48.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.oh_tags), null, Modifier.size(26.dp), tint = muted)
                Text(pin.title, Modifier.weight(1f).padding(horizontal = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(pin.detail.substringBefore(' '), color = muted, fontSize = 14.sp,
                    modifier = Modifier.semantics { text = AnnotatedString(pin.detail) })
            }
        } else {
            Cover(account, pin.id, Modifier.size(if (compact) 40.dp else 48.dp), artist = artist, group = pin.seed?.album)
            MusicRow(pin.title, pick.subtitle, false, compact = compact, hold = hold, holdLabel = "Select music",
                maxLines = categoryLabelLines(), click = open)
        }
        menu()
    }
}

@Composable
internal fun CategoryTrack(account: DroppedNeedle.Session, song: Track, detail: String, active: Boolean, grid: Boolean, compact: Boolean = false,
                           open: () -> Unit, hold: () -> Unit, more: () -> Unit) {
    if (grid) {
        Box(Modifier.fillMaxWidth().padding(bottom = if (compact) 4.dp else 12.dp)) {
            Column(Modifier.combinedClickable(role = Role.Button, onClick = open, onLongClick = hold, onLongClickLabel = "Select tracks")) {
                Cover(account, song, Modifier.fillMaxWidth().aspectRatio(1f))
                Text(song.title, Modifier.padding(top = if (compact) 0.dp else 4.dp), color = if (active) lime else lettering,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, color = muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.align(Alignment.TopEnd)) { AlbumIcon("More for " + song.title, R.drawable.oh_ellipsis_vertical, click = more) }
        }
    } else Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 60.dp), verticalAlignment = Alignment.CenterVertically) {
        // Artwork shares the row's actions. Keep a single accessible target on the track title.
        Box(Modifier.size(48.dp).clearAndSetSemantics {}.combinedClickable(onClick = open, onLongClick = hold),
            contentAlignment = Alignment.Center) {
            Cover(account, song, Modifier.size(if (compact) 40.dp else 48.dp))
        }
        MusicRow(song.title, detail, active, hold = hold, compact = true, maxLines = categoryLabelLines(), click = open)
        AlbumIcon("More for " + song.title, R.drawable.oh_ellipsis_vertical, raised = false, click = more)
    }
}
