package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import app.otohari.playback.LibraryPlayer
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.otohari.core.*

@Composable
internal fun ColumnScope.AlbumVersions(account: DroppedNeedle.Session, player: LibraryPlayer, library: List<Track>,
                                        pin: Pin?, profile: AlbumProfile?,
                                        television: Boolean, expired: () -> Unit, open: (Pin) -> Unit,
                                        item: CatalogItem? = null, weekly: WeeklyAlbum? = null, close: () -> Unit) {
    require((item == null) != (pin == null))
    var notes by remember { mutableStateOf<AlbumNotes?>(null) }
    var coverTarget by remember(account, pin, profile) { mutableStateOf<AlbumCoverTarget?>(null) }
    var confirmCover by remember(account, pin, profile) { mutableStateOf(false) }
    LaunchedEffect(account, pin, profile) {
        if (pin != null && profile != null) coverTarget = optional(expired) { account.albumCoverTarget(pin, profile) }
    }
    var confirm by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var receipt by remember { mutableStateOf("") }
    LaunchedEffect(item) {
        item?.group?.let { group -> notes = optional(expired) { account.albumNotes(group) } }
    }
    var copies by remember { mutableStateOf<List<AlbumCopy>?>(null) }
    var editions by remember { mutableStateOf<List<AlbumEdition>?>(null) }
    var selected by remember { mutableStateOf<AlbumEdition?>(null) }
    var songs by remember { mutableStateOf<List<EditionSong>?>(null) }
    var copyAttempt by remember { mutableIntStateOf(1) }
    var editionAttempt by remember { mutableIntStateOf(if (item == null) 0 else 1) }
    var songAttempt by remember { mutableIntStateOf(0) }
    var copyError by remember { mutableStateOf(false) }
    var editionError by remember { mutableStateOf(false) }
    var songError by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var returnTo by remember { mutableStateOf<String?>(null) }
    fun back() {
        if (sending) return
        val target = selected ?: return close()
        val index = editions.orEmpty().indexOf(target)
        selected = null
        if (index >= 0) scope.launch {
            scroll.scrollToItem(2 + copies.orEmpty().size + index)
            if (television) returnTo = target.release
        }
    }
    BackHandler { back() }
    if (pin != null) LaunchedEffect(copyAttempt) {
        copyError = false
        copies = optional(expired) { account.albumCopies(pin) }
        copyError = copies == null
    }
    val copy = remember(pin, profile) { pin?.forEditions(profile) }
    if (editionAttempt > 0) LaunchedEffect(editionAttempt) {
        editionError = false
        editions = optional(expired) { if (item != null) account.albumEditions(item) else account.albumEditions(requireNotNull(copy)) }
        editionError = editions == null
    }
    val songRequests = rememberSongRequests(account, pin ?: item, television, expired)
    val choice = selected
    val canPreview = !account.offlineOnly && player.listeningAlong.collectAsState().value == null &&
        player.downloads?.online != false && !player.preferences.offlineOnly.collectAsState().value
    val albumSample = item?.takeIf { canPreview && it.artist.isNotBlank() && it.title.isNotBlank() }
    val samples = remember(choice, songs, library, item, profile, pin) {
        choice?.songPreviews(songs.orEmpty(), library, item?.artist ?: profile?.credit?.takeIf { it.isNotBlank() } ?: profile?.artist?.title.orEmpty(),
            item?.title ?: pin?.title.orEmpty()).orEmpty()
    }
    var flames by remember(choice, songs) { mutableStateOf(emptyMap<String, Flame>()) }
    LaunchedEffect(choice, songs) {
        if (choice != null) songs?.let { flames = optional(expired) { account.editionFlames(it) }.orEmpty() }
    }
    if (choice != null) LaunchedEffect(choice, songAttempt) {
        songError = false
        songs = optional(expired) { if (item != null) account.editionSongs(item, choice) else account.editionSongs(requireNotNull(copy), choice) }
        songError = songs == null
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val backFocus = remember { FocusRequester() }
        Box(Modifier.focusRequester(backFocus)) { Key("Back", click = ::back) }
        if (television) FocusRemoteAction(backFocus)
        Text(pin?.title ?: requireNotNull(item).title, Modifier.weight(1f).padding(start = 12.dp), color = lime, maxLines = 2)
    }
    val showRequests = serverRequestsAllowed
    val requestable = showRequests && item?.requestable == true && !item.requested && item.artist.isNotBlank() &&
        editions.orEmpty().none { it.owned } && (editions != null || editionError)
    if (confirmCover && pin != null) coverTarget?.let { target ->
        AlertDialog(onDismissRequest = { confirmCover = false },
            title = { Text("Refresh cover on DN?") },
            text = { Text("Ask DN to fetch new artwork for " + pin.title +
                " from Cover Art Archive for everyone on this server. Local files stay unchanged.") },
            dismissButton = { Key("Cancel") { confirmCover = false } },
            confirmButton = { Key("Refresh") {
                if (!sending) {
                    confirmCover = false
                    sending = true
                    receipt = ""
                    scope.launch {
                        try {
                            receipt = optional(expired) { account.refreshAlbumCover(target) }
                                ?: "Couldn’t confirm the cover refresh. Reopen the album to check."
                        } finally { sending = false }
                    }
                }
            } })
    }
    if (item != null && confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Request " + item.title + " on DN?") },
        text = { Text(item.artist + "\n" + (choice?.description ?: "Any edition")) },
        dismissButton = { Key("Cancel") { confirm = false } },
        confirmButton = { Key("Request") {
            if (!sending) {
                confirm = false
                sending = true
                scope.launch {
                    try {
                        receipt = optional(expired) { account.requestAlbum(item, choice) }
                            ?: "Couldn’t confirm the request. Check Requests before trying again."
                    } finally { sending = false }
                }
            }
        } })
    if (receipt.isNotEmpty()) Text(receipt, color = lime)
    else if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(if (television) 6.dp else 10.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        if (item != null) item {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Cover(account, "", Modifier.size(if (television) 96.dp else 94.dp), tile = "group:" + item.group)
                Column(Modifier.weight(1f)) {
                    Text(item.artist, color = lime)
                    if (item.context.isNotEmpty()) Text(item.context, color = muted)
                    if (showRequests && item.requested) Text("Requested")
                    else if (choice == null && requestable && !sending && receipt.isEmpty())
                        Key("Request album") { confirm = true }
                    WebDetail(account.webAlbum(item.group), "Open album in web app", television)
                    notes?.let { info ->
                        if (info.tags.isNotEmpty()) Text(info.tags.joinToString(" · "), color = muted)
                        if (info.summary.isNotEmpty()) {
                            var expanded by remember { mutableStateOf(false) }
                            Key(if (expanded) "Less" else "About") { expanded = !expanded }
                            if (expanded) Text(info.summary, Modifier.focusable(television))
                        }
                    }
                }
            }
        }
        if (pin != null) item {
            Heading("In your library")
            Text("Current copy", color = lime)
            Text(profile?.copyLabel?.ifBlank { null } ?: pin.title)
            if (coverTarget != null && !sending) Key("Refresh cover") { confirmCover = true }
            if (copyError) Key("Retry library copies") { copyAttempt++ }
            else if (copies == null) LinearProgressIndicator()
            else if (copies.isNullOrEmpty()) Text("No other copies found.", color = muted)
        }
        items(copies.orEmpty(), key = { it.pin.key }) { copy ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(account, copy.pin.id, Modifier.size(60.dp))
                Text(copy.description, Modifier.weight(1f))
                Key("Open") { open(copy.pin) }
            }
        }
        item {
            Heading("Catalog editions")
            when {
                editionAttempt == 0 -> Key("Browse editions") { editionAttempt++ }
                editionError -> Key("Retry editions") { editionAttempt++ }
                editions == null -> LinearProgressIndicator()
                editions.isNullOrEmpty() -> {
                    Text("No editions found.", color = muted)
                    if (albumSample != null) SampleButton(albumSample, player, television, expired, headphones = true, weekly = weekly)
                }
                choice == null -> Text("Select an edition to see its track list.", color = muted)
            }
        }
        editions.orEmpty().forEach { edition ->
            item(key = edition.release) {
                val active = choice == edition
                val label = listOfNotNull(if (profile?.release == edition.release) "Current copy"
                    else if (edition.owned || copies.orEmpty().any { it.release == edition.release }) "In library" else null,
                    if (edition.pinned) "Pinned" else null).joinToString(" · ")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        if (label.isNotEmpty()) Text(label, color = lime)
                        Text(edition.description)
                    }
                    val requester = remember { FocusRequester() }
                    Box(Modifier.focusRequester(requester)) {
                        Key(if (active) "Hide" else "Tracks", active) {
                            if (sending) return@Key
                            songs = null
                            songError = false
                            selected = if (active) null else edition
                        }
                    }
                    if (returnTo == edition.release) LaunchedEffect(edition.release) {
                        withFrameNanos { }
                        requester.requestFocus()
                        returnTo = null
                    }
                }
            }
            if (edition == choice) {
                if (requestable && !sending && receipt.isEmpty()) item {
                    Key("Request this edition") { confirm = true }
                }
                if (songError || songs.isNullOrEmpty()) item {
                    when {
                        songError -> Key("Retry track list") { songAttempt++ }
                        songs == null -> LinearProgressIndicator()
                        songs.isNullOrEmpty() -> {
                            Text("No tracks listed.", color = muted)
                            if (!edition.owned && albumSample != null)
                                SampleButton(albumSample, player, television, expired, headphones = true, weekly = weekly)
                        }
                    }
                }
                itemsIndexed(songs.orEmpty(), key = { index, _ -> edition.release + ":" + index }) { index, song ->
                    val candidate = samples[index]
                    val sample = candidate?.takeIf { canPreview }
                    val request = if (songRequests != null && candidate != null && (pin != null || requestable && receipt.isEmpty()))
                        account.editionRequest(song, candidate)
                    else null
                    var focused by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().onFocusChanged { focused = it.hasFocus }.focusable(television && sample == null)
                        .padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (flames.isNotEmpty()) FlameIcon(flames[song.recording])
                        Text(song.number, color = muted)
                        Column(Modifier.weight(1f)) {
                            Text(song.title, color = if (focused) lime else MaterialTheme.colorScheme.onSurface)
                            if (request != null && !television && song.duration.isNotBlank()) Text(song.duration, color = muted)
                        }
                        if (request == null || television) Text(song.duration, color = muted)
                        if (sample != null) Box(Modifier.width(if (television) 138.dp else 48.dp)) {
                            SampleButton(sample, player, television, expired, headphones = true, weekly = weekly)
                        }
                        if (songRequests != null && request != null) RequestSong(songRequests, request)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CatalogDetails(account: DroppedNeedle.Session, player: LibraryPlayer, item: CatalogItem, television: Boolean, expired: () -> Unit,
                            weekly: WeeklyAlbum? = null, label: String = "Details") {
    if (item.kind != CatalogKind.Album || item.group == null) return
    var showing by remember(item) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Key(label) {
        showing = true
        weekly?.let { scope.launch { account.reportOpened(it) } }
    }
    if (showing) CatalogAlbumDialog(account, player, item, television, expired, weekly) { showing = false }
}

@Composable
internal fun CatalogAlbumDialog(account: DroppedNeedle.Session, player: LibraryPlayer, item: CatalogItem, television: Boolean,
                                expired: () -> Unit, weekly: WeeklyAlbum? = null, close: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = close,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = ink, contentColor = lettering) {
            Column(Modifier.safeDrawingPadding().padding(if (television) 40.dp else 16.dp)) {
                AlbumVersions(account, player, emptyList(), null, null, television, expired, {}, item, weekly, close)
            }
        }
    }
}
