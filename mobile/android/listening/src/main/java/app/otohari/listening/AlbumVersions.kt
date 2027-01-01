package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import app.otohari.playback.LibraryPlayer
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    var permissions by remember(account, pin) { mutableStateOf(LibraryPermissions("user")) }
    var editionStatus by remember(account, pin) { mutableStateOf<LibraryEditionStatus?>(null) }
    var pendingPlan by remember(account, pin) { mutableStateOf<LibraryEditionPlan?>(null) }
    var useAnyway by remember(pendingPlan) { mutableStateOf(false) }
    var sharedRemoval by remember(account, pin) { mutableStateOf<SharedRemoval?>(null) }
    var confirmDeleteAlbum by remember(account, pin) { mutableStateOf(false) }
    var stopWantedOnDelete by remember(account, pin) { mutableStateOf(true) }
    var albumRemoval by remember(account, pin) { mutableStateOf<RemovalReceipt?>(null) }
    LaunchedEffect(account, pin, profile) {
        if (pin != null && profile != null) coverTarget = optional(expired) { account.albumCoverTarget(pin, profile) }
        if (pin != null && !television && !account.offlineOnly) {
            permissions = optional(expired) { account.libraryPermissions() } ?: LibraryPermissions("user")
            editionStatus = optional(expired) { account.albumEditionStatus(pin.id) }
        }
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
    val phoneRemote = !television && item != null
    var samplingAlbum by remember { mutableStateOf<CatalogItem?>(null) }
    samplingAlbum?.let { SampleDialog(it, player, false, expired) { samplingAlbum = null } }
    var readingAbout by remember { mutableStateOf(false) }
    var remoteMenu by remember { mutableStateOf(false) }
    if (phoneRemote) LaunchedEffect(editions) {
        val list = editions
        if (selected == null && !list.isNullOrEmpty()) {
            selected = list.firstOrNull { it.owned } ?: list.firstOrNull { it.pinned } ?: list.first()
        }
    }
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
    if (!phoneRemote) {
        if (television) Row(verticalAlignment = Alignment.CenterVertically) {
            val backFocus = remember { FocusRequester() }
            Box(Modifier.focusRequester(backFocus)) { Key("Back", click = ::back) }
            FocusRemoteAction(backFocus)
            Text(pin?.title ?: requireNotNull(item).title, Modifier.weight(1f).padding(start = 12.dp), color = lime, maxLines = 2)
            item?.let { CatalogPinAction(it.homePin, true) }
        } else Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = ::back)
            Column(Modifier.weight(1f)) {
                Text(pin?.title ?: requireNotNull(item).title, Modifier.semantics { heading() }, color = lettering,
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Copies & editions", color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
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
    if (receipt.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(receipt, Modifier.weight(1f), color = lime)
        albumRemoval?.takeIf { it.removalId != null }?.let { removed ->
            if (!sending) {
                val restore: () -> Unit = {
                    sending = true
                    scope.launch {
                        try {
                            receipt = optional(expired) { account.putBackRemoval(removed) }
                                ?: "Couldn’t restore from recycle bin. Check DroppedNeedle."
                            albumRemoval = null
                            copyAttempt++
                        } finally { sending = false }
                    }
                }
                if (television) Key("Put back", click = restore)
                else SecondaryButton(onClick = restore, shape = RoundedCornerShape(12.dp)) { Text("Put back") }
            }
        }
    }
    else if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    pendingPlan?.let { plan ->
        AlertDialog(
            onDismissRequest = { if (!sending) pendingPlan = null },
            title = { Text("Change edition on DN?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (plan.title.isNotEmpty()) Text(plan.title, color = lime)
                    Text(plan.summary)
                    Text("Changes the library edition for everyone on this server.", color = muted)
                    if (plan.overrideNeeded) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DraftCheck(useAnyway, { useAnyway = it })
                            Text("No files matched automatically — use this edition anyway", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            dismissButton = { Key("Cancel") { pendingPlan = null } },
            confirmButton = {
                Key("Apply edition") {
                    if (!sending && (!plan.overrideNeeded || useAnyway)) {
                        val chosen = plan
                        val force = useAnyway
                        pendingPlan = null
                        sending = true
                        receipt = ""
                        scope.launch {
                            try {
                                val applied = optional(expired) { account.applyAlbumEdition(chosen, force) }
                                if (applied != null) {
                                    editionStatus = applied.status ?: optional(expired) { account.albumEditionStatus(chosen.status.albumId) }
                                    receipt = applied.message
                                    copyAttempt++
                                    editionAttempt++
                                } else {
                                    receipt = "Edition changed elsewhere or couldn’t be saved. Reload to check."
                                }
                            } finally { sending = false }
                        }
                    }
                }
            },
        )
    }
    if (confirmDeleteAlbum && pin != null) {
        AlertDialog(
            onDismissRequest = { if (!sending) confirmDeleteAlbum = false },
            title = { Text(if (sharedRemoval == null) "Remove album from DN library?" else "Remove from other people’s libraries?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (sharedRemoval != null) Text("Other listeners have this music. Removing it also takes it out of their libraries.", color = warning)
                    Text("Moves “${pin.title}” files to DroppedNeedle’s recycle bin for everyone on this server. You can put them back right after or from DroppedNeedle.")
                    if (showRequests && sharedRemoval == null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DraftCheck(stopWantedOnDelete, { stopWantedOnDelete = it })
                            Text("Stop Wanted watcher for this album")
                        }
                    }
                }
            },
            dismissButton = { Key("Cancel") { confirmDeleteAlbum = false } },
            confirmButton = {
                Key(if (sharedRemoval == null) "Move to recycle bin" else "Remove for everyone") {
                    if (!sending) {
                        val confirmation = sharedRemoval
                        sharedRemoval = null
                        confirmDeleteAlbum = false
                        sending = true
                        receipt = ""
                        scope.launch {
                            try {
                                val removed = account.removeLibraryAlbum(pin.id, pin.title, showRequests && stopWantedOnDelete, confirmation)
                                albumRemoval = removed
                                receipt = removed.message
                                copyAttempt++
                            } catch (e: CancellationException) { throw e }
                              catch (_: SessionExpired) { expired() }
                              catch (e: SharedRemoval) {
                                  if (e.canConfirm) { sharedRemoval = e; confirmDeleteAlbum = true }
                                  else receipt = "Other listeners have this album. Only an administrator can remove it."
                              }
                              catch (_: Exception) { receipt = "Album changed elsewhere or couldn’t be removed. Reopen to check." }
                            finally { sending = false }
                        }
                    }
                }
            },
        )
    }
    if (readingAbout && notes?.summary?.isNotEmpty() == true) {
        AlertDialog(onDismissRequest = { readingAbout = false }, title = { Text("About this album") },
            text = { Text(notes!!.summary, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { Key("Close") { readingAbout = false } })
    }
    if (phoneRemote) {
        val language = LocalLanguage.current.active
        val statusParts = remember(item, editions, showRequests) {
            buildList {
                if (item.context.isNotBlank()) add(item.context)
                if (editions.orEmpty().any { it.owned }) add("In library")
                else if (showRequests && item.requested) add("Requested")
            }.joinToString(" · ")
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item("remote-hero") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.requiredWidth(minOf(maxWidth + 32.dp, 520.dp)).aspectRatio(1.25f).heightIn(max = 340.dp)) {
                            Cover(account, "", Modifier.fillMaxSize(), tile = "group:" + item.group)
                            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                                0f to Color.Transparent, .52f to Color.Transparent, .92f to ink.copy(alpha = .95f), 1f to ink)))
                            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                                AlbumIcon("Back", R.drawable.oh_arrow_left, click = close)
                                Spacer(Modifier.weight(1f))
                                CatalogPinAction(item.homePin, false)
                                Box {
                                    AlbumIcon("More album options", R.drawable.oh_ellipsis_vertical) { remoteMenu = true }
                                    ListeningMenu(remoteMenu, { remoteMenu = false }) {
                                        if (requestable && !sending && receipt.isEmpty()) {
                                            DropdownMenuItem(
                                                text = { Text(if (choice != null) "Request this edition" else "Request album") },
                                                leadingIcon = { Icon(painterResource(R.drawable.oh_download), null, Modifier.size(18.dp)) },
                                                onClick = { remoteMenu = false; confirm = true }
                                            )
                                        }
                                        if (albumSample != null) {
                                            DropdownMenuItem(
                                                text = { Text(language[InterfaceLabel.PreviewMusic]) },
                                                leadingIcon = { Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(18.dp)) },
                                                onClick = {
                                                    remoteMenu = false
                                                    if (player.preview.open(albumSample, weekly)) samplingAlbum = albumSample
                                                }
                                            )
                                        }
                                        WebDetail(account.webAlbum(item.group), "Open album in web app", dropdown = true) { remoteMenu = false }
                                    }
                                }
                            }
                            Text(item.title, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 18.dp),
                                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = lettering, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                    if (item.artist.isNotBlank()) Text(item.artist, Modifier.padding(top = 8.dp, bottom = 4.dp),
                        fontSize = 17.sp, color = lime, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (statusParts.isNotBlank()) Text(statusParts, color = muted, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium)
                    FlowRow(Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val previewPrimary = albumSample != null && !(requestable && !sending && receipt.isEmpty())
                        if (requestable && !sending && receipt.isEmpty()) {
                            PrimaryButton(onClick = { confirm = true }, modifier = Modifier.heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
                                Icon(painterResource(R.drawable.oh_download), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Request album", fontWeight = FontWeight.Bold)
                            }
                        }
                        if (albumSample != null) {
                            val previewDesc = language[InterfaceLabel.PreviewMusic] + " " + albumSample.title
                            if (previewPrimary) {
                                PrimaryButton(onClick = {
                                    if (player.preview.open(albumSample, weekly)) samplingAlbum = albumSample
                                }, modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 128.dp)
                                    .semantics { contentDescription = previewDesc },
                                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
                                    Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(language[InterfaceLabel.PreviewMusic], fontWeight = FontWeight.Bold)
                                }
                            } else {
                                SecondaryButton(onClick = {
                                    if (player.preview.open(albumSample, weekly)) samplingAlbum = albumSample
                                }, modifier = Modifier.heightIn(min = 48.dp)
                                    .semantics { contentDescription = previewDesc }) {
                                    Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(language[InterfaceLabel.PreviewMusic])
                                }
                            }
                        }
                    }
                    if (receipt.isNotEmpty()) Text(receipt, Modifier.padding(bottom = 8.dp), color = lime, textAlign = TextAlign.Center)
                    else if (sending) LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
                }
            }
            item("remote-editions-bar") {
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = muted.copy(alpha = .28f))
                when {
                    editionError -> Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Couldn’t load editions.", color = muted)
                        SecondaryButton(onClick = { editionAttempt++ }) { Text("Retry") }
                    }
                    editions == null -> Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Loading track list…", color = muted, style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = lime)
                    }
                    editions.isNullOrEmpty() -> Text("No track list available for this album.", Modifier.padding(vertical = 8.dp), color = muted)
                    else -> {
                        val list = editions.orEmpty()
                        val activeEdition = choice ?: list.first()
                        val trackCount = songs?.size
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Tracks", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = lettering)
                                if (trackCount != null && trackCount > 0) {
                                    Text(if (trackCount == 1) "1 track" else "$trackCount tracks",
                                        color = muted, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            if (list.size > 1) {
                                PhoneChoice("Edition (${list.size})", list, activeEdition, { it.description }) { picked ->
                                    if (!sending && picked != selected) {
                                        songs = null
                                        songError = false
                                        selected = picked
                                    }
                                }
                            } else {
                                Text(activeEdition.description, color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if (choice != null) {
                if (songError || songs.isNullOrEmpty()) item("remote-song-state") {
                    when {
                        songError -> Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Couldn’t load tracks.", color = muted)
                            SecondaryButton(onClick = { songAttempt++ }) { Text("Retry") }
                        }
                        songs == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp), color = lime)
                        songs.isNullOrEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("No tracks listed.", Modifier.padding(top = 8.dp), color = muted)
                            if (!choice.owned && albumSample != null) {
                                SampleButton(albumSample, player, false, expired, headphones = true, weekly = weekly)
                            }
                        }
                    }
                }
                itemsIndexed(songs.orEmpty(), key = { index, _ -> choice.release + ":" + index }) { index, song ->
                    val candidate = samples[index]
                    val sample = candidate?.takeIf { canPreview }
                    val request = if (songRequests != null && candidate != null && requestable && receipt.isEmpty())
                        account.editionRequest(song, candidate)
                    else null
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (flames.isNotEmpty()) FlameIcon(flames[song.recording])
                        Text(song.number, Modifier.widthIn(min = 27.dp), textAlign = TextAlign.Center,
                            color = muted, style = MaterialTheme.typography.bodyMedium)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(song.title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium,
                                color = lettering, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (song.duration.isNotBlank()) Text(song.duration, fontSize = 13.sp, color = muted)
                        }
                        if (sample != null) Box(Modifier.width(48.dp)) {
                            SampleButton(sample, player, false, expired, headphones = true, weekly = weekly)
                        }
                        if (songRequests != null && request != null) RequestSong(songRequests, request)
                    }
                }
            }
            notes?.let { info ->
                if (info.summary.isNotEmpty() || info.tags.isNotEmpty()) item("remote-footer") {
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (info.summary.isNotEmpty()) {
                            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = muted.copy(alpha = .28f))
                            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { readingAbout = true }) {
                                Text("About this album", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = lettering)
                                Text(info.summary, Modifier.padding(top = 6.dp), color = muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (info.tags.isNotEmpty()) {
                            Heading("Genres")
                            Text(info.tags.joinToString(" · "), color = muted)
                        }
                    }
                }
            }
        }
        return
    }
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
            if (television) {
                Heading("In your library")
                Text("Current copy", color = lime)
                Text(profile?.copyLabel?.ifBlank { null } ?: pin.title)
                if (coverTarget != null && !sending) Key("Refresh cover") { confirmCover = true }
                if (copyError) Key("Retry library copies") { copyAttempt++ }
                else if (copies == null) LinearProgressIndicator()
                else if (copies.isNullOrEmpty()) Text("No other copies found.", color = muted)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Heading("In your library")
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Cover(account, pin.id, Modifier.size(60.dp).clip(RoundedCornerShape(10.dp)))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("Current copy", color = lime, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    Text(profile?.copyLabel?.ifBlank { null } ?: pin.title, color = lettering,
                                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    editionStatus?.let { status ->
                                        Text("Edition status · ${status.stateLabel}", color = muted, style = MaterialTheme.typography.bodySmall)
                                        if (status.reason.isNotEmpty()) Text(status.reason, color = muted, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                editionStatus?.let { status ->
                                    if (!account.offlineOnly && permissions.canCurate && !status.busy && !sending) {
                                        if (status.canConfirm) SecondaryButton(onClick = {
                                            sending = true
                                            receipt = ""
                                            scope.launch {
                                                try {
                                                    val updated = optional(expired) { account.confirmAlbumEdition(status) }
                                                    if (updated != null) {
                                                        editionStatus = updated
                                                        receipt = "Edition confirmed on DroppedNeedle."
                                                    } else receipt = "Couldn’t confirm edition. Reopen to check."
                                                } finally { sending = false }
                                            }
                                        }, shape = RoundedCornerShape(12.dp)) { Text("Confirm edition") }
                                        if (status.canUndo) SecondaryButton(onClick = {
                                            sending = true
                                            receipt = ""
                                            scope.launch {
                                                try {
                                                    val updated = optional(expired) { account.undoAlbumEdition(status) }
                                                    if (updated != null) {
                                                        editionStatus = updated
                                                        receipt = "Reverted last edition change."
                                                        copyAttempt++
                                                    } else receipt = "Couldn’t undo edition change. Reopen to check."
                                                } finally { sending = false }
                                            }
                                        }, shape = RoundedCornerShape(12.dp)) { Text("Undo edition change") }
                                        if (status.canReset) SecondaryButton(onClick = {
                                            sending = true
                                            receipt = ""
                                            scope.launch {
                                                try {
                                                    val updated = optional(expired) { account.resetAlbumEdition(status) }
                                                    if (updated != null) {
                                                        editionStatus = updated
                                                        receipt = "DroppedNeedle will choose the edition automatically."
                                                        copyAttempt++
                                                    } else receipt = "Couldn’t reset edition. Reopen to check."
                                                } finally { sending = false }
                                            }
                                        }, shape = RoundedCornerShape(12.dp)) { Text("Let DN choose") }
                                    }
                                }
                                if (coverTarget != null && !sending) SecondaryButton(onClick = { confirmCover = true },
                                    shape = RoundedCornerShape(12.dp)) {
                                    Icon(painterResource(R.drawable.oh_refresh_cw), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Refresh cover")
                                }
                            }
                            if (!account.offlineOnly && permissions.isAdmin && !sending && albumRemoval == null) {
                                HorizontalDivider(color = muted.copy(alpha = .25f))
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Library file management", color = muted, style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = { sharedRemoval = null; confirmDeleteAlbum = true },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)) {
                                    Icon(painterResource(R.drawable.oh_trash), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Remove album from DN library…", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                    when {
                        copyError -> SecondaryButton(onClick = { copyAttempt++ }, shape = RoundedCornerShape(12.dp)) { Text("Retry library copies") }
                        copies == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        copies.isNullOrEmpty() -> Text("No other copies found.", color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        items(copies.orEmpty(), key = { it.pin.key }) { copy ->
            if (television) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Cover(account, copy.pin.id, Modifier.size(60.dp))
                    Text(copy.description, Modifier.weight(1f))
                    Key("Open") { open(copy.pin) }
                }
            } else {
                Surface(onClick = { open(copy.pin) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                    color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(account, copy.pin.id, Modifier.size(54.dp).clip(RoundedCornerShape(8.dp)))
                        Text(copy.description, Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.bodyMedium)
                        SecondaryButton(onClick = { open(copy.pin) }, shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Open") }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Heading("Catalog editions")
                when {
                    editionAttempt == 0 -> {
                        if (television) Key("Browse editions") { editionAttempt++ }
                        else SecondaryButton(onClick = { editionAttempt++ }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)) {
                            Icon(painterResource(R.drawable.oh_disc_3), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Browse editions")
                        }
                    }
                    editionError -> {
                        if (television) Key("Retry editions") { editionAttempt++ }
                        else SecondaryButton(onClick = { editionAttempt++ }, shape = RoundedCornerShape(12.dp)) { Text("Retry editions") }
                    }
                    editions == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    editions.isNullOrEmpty() -> {
                        Text("No editions found.", color = muted)
                        if (albumSample != null) SampleButton(albumSample, player, television, expired, headphones = true, weekly = weekly)
                    }
                    choice == null -> Text("Select an edition to see its track list.", color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        editions.orEmpty().forEach { edition ->
            item(key = edition.release) {
                val active = choice == edition
                val label = listOfNotNull(if (profile?.release == edition.release) "Current copy"
                    else if (edition.owned || copies.orEmpty().any { it.release == edition.release }) "In library" else null,
                    if (edition.pinned) "Pinned" else null).joinToString(" · ")
                val requester = remember { FocusRequester() }
                val status = editionStatus
                val canUseEdition = pin != null && !television && !account.offlineOnly && permissions.canCurate &&
                    status != null && !status.busy && status.releaseMbid != edition.release
                val useEditionAction: () -> Unit = {
                    if (!sending && status != null) {
                        sending = true
                        receipt = ""
                        scope.launch {
                            try {
                                val plan = optional(expired) { account.albumEditionPlan(status, edition.release) }
                                if (plan != null) pendingPlan = plan
                                else receipt = "Couldn’t preview this edition change."
                            } finally { sending = false }
                        }
                    }
                }
                val toggleTracks: () -> Unit = {
                    if (!sending) {
                        songs = null
                        songError = false
                        selected = if (active) null else edition
                    }
                }
                if (television) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            if (label.isNotEmpty()) Text(label, color = lime)
                            Text(edition.description)
                        }
                        Box(Modifier.focusRequester(requester)) {
                            Key(if (active) "Hide" else "Tracks", active, click = toggleTracks)
                        }
                        if (returnTo == edition.release) LaunchedEffect(edition.release) {
                            withFrameNanos { }
                            requester.requestFocus()
                            returnTo = null
                        }
                    }
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, if (active) lime.copy(alpha = .55f) else MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (label.isNotEmpty()) Text(label, color = lime, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            Text(edition.description, color = lettering, style = MaterialTheme.typography.bodyMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (canUseEdition) {
                                    PrimaryButton(onClick = useEditionAction, modifier = Modifier.heightIn(min = 40.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                                        Text("Use edition", fontWeight = FontWeight.Bold)
                                    }
                                }
                                SecondaryButton(onClick = toggleTracks, shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                                    Text(if (active) "Hide" else "Tracks")
                                }
                            }
                        }
                    }
                }
            }
            if (edition == choice) {
                if (requestable && !sending && receipt.isEmpty()) item {
                    if (television) Key("Request this edition") { confirm = true }
                    else PrimaryButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("Request this edition", fontWeight = FontWeight.Bold)
                    }
                }
                if (songError || songs.isNullOrEmpty()) item {
                    when {
                        songError -> {
                            if (television) Key("Retry track list") { songAttempt++ }
                            else SecondaryButton(onClick = { songAttempt++ }, shape = RoundedCornerShape(12.dp)) { Text("Retry track list") }
                        }
                        songs == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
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
            Column(Modifier.safeDrawingPadding().padding(if (television) 40.dp else 0.dp)) {
                AlbumVersions(account, player, emptyList(), null, null, television, expired, {}, item, weekly, close)
            }
        }
    }
}
