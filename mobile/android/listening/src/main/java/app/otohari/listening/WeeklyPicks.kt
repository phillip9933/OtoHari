package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.WeeklyPicks(account: DroppedNeedle.Session, player: LibraryPlayer, television: Boolean, foreground: Boolean,
                                     initial: WeeklyTab, selected: WeeklyAlbum?, expired: () -> Unit,
                                     open: (Pin) -> Unit, played: (() -> Unit)? = null, close: () -> Unit) {
    val language = LocalLanguage.current.active
    val showRequests = serverRequestsAllowed
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    var single by remember { mutableStateOf(selected) }
    var tab by remember { mutableStateOf(if (initial == WeeklyTab.Kept) WeeklyTab.Past else initial) }
    var applied by remember { mutableStateOf(PastFilter(answer = if (initial == WeeklyTab.Kept) PastAnswer.Kept else PastAnswer.All)) }
    var editing by remember { mutableStateOf(false) }
    val filterButton = remember { FocusRequester() }
    var restoreFilter by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf<WeeklyPage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var explanations by remember { mutableStateOf(emptyMap<String, PickReason>()) }
    var taste by remember { mutableStateOf<List<TasteArtist>?>(null) }
    var adding by remember { mutableStateOf<Pair<Long, WeeklyAlbum>?>(null) }
    val station by player.stationStatus.collectAsState()
    var options by remember { mutableStateOf<WeeklyAlbum?>(null) }
    var answers by remember { mutableStateOf<List<DiscoverAnswer>?>(null) }
    var restoreAnswers by remember { mutableStateOf(false) }
    val answersButton = remember { FocusRequester() }
    var undo by remember { mutableStateOf<DiscoverAnswer?>(null) }
    var addingArtist by remember { mutableStateOf(false) }
    var restoreArtistButton by remember { mutableStateOf(false) }
    var refreshAfterUndo by remember { mutableStateOf(false) }
    var receipts by remember { mutableStateOf(emptyMap<String, String>()) }
    fun back() {
        if (writing) return
        if (editing) { restoreFilter = television; editing = false; return }
        if (answers != null) { if (!busy) { restoreAnswers = television; answers = null; message = null } }
        else close()
    }
    BackHandler { back() }
    fun runAction(failure: String, write: Boolean = false, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        writing = write
        message = null
        scope.launch {
            try { work() }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: AnswerChanged) {
                if (answers != null) refreshAfterUndo = true
                message = language[InterfaceLabel.AnswersChanged]
            }
            catch (_: Exception) { message = failure }
            finally { busy = false; writing = false }
        }
    }
    fun load(section: WeeklyTab, cursor: String? = null, pick: WeeklyAlbum? = null, filter: PastFilter = applied) = runAction(language[InterfaceLabel.PicksFailed]) {
        tab = section
        applied = filter
        editing = false
        single = pick
        if (cursor == null) {
            // The list is absent until the first response. A suspending scroll here waits for that list.
            scroll.requestScrollToItem(0)
            page = null
            explanations = emptyMap()
            receipts = emptyMap()
        }
        val result = account.weekly(section, cursor, filter, language)
        page = if (pick != null) result.selected(pick) else if (cursor == null) result else page?.append(result)
    }
    fun review() = runAction(language[InterfaceLabel.AnswersFailed]) {
        answers = account.discoverAnswers()
    }
    LaunchedEffect(Unit) { load(tab, pick = single) }
    LaunchedEffect(answers == null) {
        if (answers == null && refreshAfterUndo) {
            refreshAfterUndo = false
            load(tab, pick = single)
        }
    }
    if (addingArtist) {
        DiscoverChoicesScreen(account, "", television, expired, artistsOnly = true) {
            restoreArtistButton = television
            addingArtist = false
        }
        return
    }
    // Keep the list mounted so the remote returns to the same album after a sample.
    var sampling by remember { mutableStateOf<CatalogItem?>(null) }
    sampling?.let { SampleDialog(it, player, television, expired) { sampling = null } }
    var artistPage by remember { mutableStateOf<Pair<Int, CatalogArtist>?>(null) }
    var returnToArtist by remember { mutableStateOf<Int?>(null) }
    artistPage?.let { (index, artist) ->
        ArtistCatalog(account, artist, player, television, false, expired,
            open = { pin -> close(); open(pin) },
            play = { songs, position -> player.play(songs, position); (played ?: close)() }) {
            if (television) returnToArtist = index
            artistPage = null
        }
        return
    }
    taste?.let { Taste(account, it, television, expired) { taste = null }; return }
    if (editing) {
        var draft by remember { mutableStateOf(applied) }
        var submission by remember { mutableStateOf<PastFilter?>(null) }
        var failed by remember { mutableStateOf(false) }
        val initialChoice = remember { FocusRequester() }
        // This effect belongs to the editor. Back cancels the read without changing the list.
        LaunchedEffect(submission) {
            val filter = submission ?: return@LaunchedEffect
            failed = false
            try {
                val result = account.weekly(WeeklyTab.Past, filter = filter, language = language)
                kotlin.coroutines.coroutineContext.ensureActive()
                scroll.requestScrollToItem(0)
                applied = filter
                page = result
                explanations = emptyMap()
                receipts = emptyMap()
                message = null
                restoreFilter = television
                editing = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                expired()
            } catch (_: Exception) {
                failed = true
                submission = null
            }
        }
        if (!television) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = ::back)
                Text(language[InterfaceLabel.PastWeeks], Modifier.weight(1f).semantics { heading() },
                    color = lettering, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                SecondaryButton(onClick = { if (submission == null) submission = PastFilter() },
                    enabled = submission == null, shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(language[InterfaceLabel.ResetFilter])
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (television) Heading(language[InterfaceLabel.PastWeeks])
            OutlinedTextField(draft.query, { draft = draft.copy(query = it); failed = false }, singleLine = true,
                shape = RoundedCornerShape(12.dp),
                label = { Text(language[InterfaceLabel.PickQuery]) }, modifier = Modifier.fillMaxWidth(), isError = !draft.valid,
                enabled = submission == null)
            if (!draft.valid) Text(language[InterfaceLabel.PickQueryLimit], color = MaterialTheme.colorScheme.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PastAnswer.entries.forEach { answer ->
                    val chosen = answer == draft.answer
                    Box(if (answer == applied.answer) Modifier.focusRequester(initialChoice) else Modifier) {
                        if (television) {
                            val prefix = if (chosen) "✓ " else ""
                            Key(prefix + language[answer.title], chosen) {
                                if (submission == null) { draft = draft.copy(answer = answer); failed = false }
                            }
                        } else {
                            val prefix = if (chosen) "✓ " else ""
                            FilterChip(chosen, onClick = {
                                if (submission == null) { draft = draft.copy(answer = answer); failed = false }
                            }, label = { Text(prefix + language[answer.title]) }, border = null, colors = phoneChipColors())
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { if (television) initialChoice.requestFocus() }
            if (draft.answer == PastAnswer.Kept) Text(language[InterfaceLabel.KeptHint], color = muted)
            if (submission != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) Text(language[InterfaceLabel.FilterFailed], color = MaterialTheme.colorScheme.error)
            if (television) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (draft.valid) Key(language[InterfaceLabel.ApplyFilter], true) {
                    if (submission == null) submission = draft.copy(query = draft.query.trim())
                }
                Key(language[InterfaceLabel.ResetFilter]) { if (submission == null) submission = PastFilter() }
                Key(language[InterfaceLabel.Cancel], click = ::back)
            }
        }
        if (!television) {
            HorizontalDivider(color = muted.copy(alpha = .25f))
            Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton(onClick = ::back, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) { Text(language[InterfaceLabel.Cancel]) }
                PrimaryButton(onClick = {
                    if (submission == null) submission = draft.copy(query = draft.query.trim())
                }, enabled = draft.valid && submission == null, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(language[InterfaceLabel.ApplyFilter], fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }
    answers?.let { rows ->
        if (television) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Key(language[InterfaceLabel.Back], click = ::back)
                Text(language[InterfaceLabel.Answers], modifier = Modifier.weight(1f), color = lime, fontWeight = FontWeight.Bold)
                Key(language[InterfaceLabel.Refresh]) { review() }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = ::back)
                Text(language[InterfaceLabel.Answers], Modifier.weight(1f).semantics { heading() },
                    color = lettering, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                PhoneIcon(language[InterfaceLabel.Refresh], R.drawable.oh_refresh_cw) { review() }
            }
        }
        Text(language[InterfaceLabel.AnswersAccount], color = muted, style = MaterialTheme.typography.bodySmall)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, color = muted) }
        if (rows.none { it.label != null }) Text(language[InterfaceLabel.NoAnswers], Modifier.padding(top = 12.dp), color = muted)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 4.dp else 10.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
            itemsIndexed(rows) { _, answer ->
                if (answer.label != null) {
                    if (television) {
                        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(answer.title, fontWeight = FontWeight.Bold)
                                if (answer.target == "album") Text(answer.artist, color = muted)
                                Text(answer.label(language).orEmpty(), color = lime)
                            }
                            LabeledKey(language[InterfaceLabel.UndoAnswer], language[InterfaceLabel.UndoAnswer] + " · " + answer.title) {
                                if (!busy) undo = answer
                            }
                        }
                    } else {
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(answer.title, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (answer.target == "album" && answer.artist.isNotBlank()) {
                                        Text(answer.artist, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text(answer.label(language).orEmpty(), color = lime, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                }
                                SecondaryButton(onClick = { if (!busy) undo = answer },
                                    modifier = Modifier.semantics { contentDescription = language[InterfaceLabel.UndoAnswer] + " · " + answer.title },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(language[InterfaceLabel.UndoAnswer])
                                }
                            }
                        }
                    }
                }
            }
        }
        undo?.let { answer ->
            AlertDialog(onDismissRequest = { undo = null }, title = { Text(language[InterfaceLabel.UndoQuestion]) },
                text = { Text(listOf(answer.title, answer.artist.takeIf { answer.target == "album" }, answer.label(language))
                    .filterNotNull().filter(String::isNotBlank).joinToString(" · ")) },
                dismissButton = { SongCancelKey(television, language[InterfaceLabel.Cancel]) { undo = null } },
                confirmButton = { Key(language[InterfaceLabel.UndoAnswer]) {
                    undo = null
                    runAction(language[InterfaceLabel.UndoFailed], true) {
                        account.undoAnswer(answer)
                        answers = rows.filterNot { it === answer }
                        receipts = receipts - answer.group.lowercase()
                        refreshAfterUndo = true
                        message = language[InterfaceLabel.AnswerRemoved]
                    }
                } })
        }
        return
    }
    adding?.let { (origin, album) ->
        fun add(placement: QueuePlacement) {
            adding = null
            runAction("Couldn’t load the full album. The queue hasn’t changed.") {
                val songs = account.weeklyTracks(album)
                kotlin.coroutines.coroutineContext.ensureActive()
                message = if (player.enqueueQuick(origin, songs, placement)) "Added “${album.title}” to the queue."
                    else "The queue changed. Try again with an active queue."
            }
        }
        AlertDialog(onDismissRequest = { adding = null }, title = { Text(album.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Key(language[InterfaceLabel.AlbumNext]) { add(QueuePlacement.Next) }
                    Key(language[InterfaceLabel.AddToUpNext]) { add(QueuePlacement.UpNext) }
                    Key(language[InterfaceLabel.AlbumQueueEnd]) { add(QueuePlacement.End) }
                }
            }, confirmButton = { Key(language[InterfaceLabel.Cancel]) { adding = null } })
    }
    options?.let { album ->
        AlertDialog(onDismissRequest = { options = null }, title = { Text(album.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(album.artist)
                    Text(language[InterfaceLabel.AnswersScope], color = muted)
                    for (choice in album.actions(tab).filter { showRequests || it != PickAction.Request }) {
                        Key(language[choice.title]) {
                            options = null
                            runAction("Couldn’t confirm this change. Check DroppedNeedle before trying again.", true) {
                                val text = account.decide(album, tab, choice)
                                receipts = receipts + (requireNotNull(album.group) to text)
                                message = text
                            }
                        }
                    }
                }
            }, confirmButton = { SongCancelKey(television, language[InterfaceLabel.Cancel]) { options = null } })
    }
    var singleDetails by remember { mutableStateOf<Pair<CatalogItem, WeeklyAlbum>?>(null) }
    singleDetails?.let { (item, pick) ->
        CatalogAlbumDialog(account, player, item, television, expired, pick) { singleDetails = null }
    }
    if (!television && single != null) {
        val current = page
        val album = current?.albums?.firstOrNull() ?: single!!
        val group = album.group
        var singleMenu by remember(album) { mutableStateOf(false) }
        val statusText = listOf(receipts[group] ?: album.status(language)).filter(String::isNotBlank).joinToString(" · ")
        val reason = explanations[group]?.text ?: album.reason
        val pickActions = album.actions(tab).filter { showRequests || it != PickAction.Request }
        val listeningAlong by player.listeningAlong.collectAsState()
        val previewItem = if (listeningAlong == null) album.expandedSample() else null
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("discover-album-hero") {
                Column(Modifier.fillMaxWidth().pickVisibility(account, album, foreground && sampling == null),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.requiredWidth(minOf(maxWidth + 32.dp, 520.dp)).aspectRatio(1.22f)) {
                            if (album.local != null) Cover(account, requireNotNull(album.local).id, Modifier.fillMaxSize())
                            else if (group != null) Cover(account, "", Modifier.fillMaxSize(), tile = "group:$group")
                            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                                0f to Color.Transparent, .52f to Color.Transparent, .92f to ink.copy(alpha = .95f), 1f to ink)))
                            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                                AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, click = ::back)
                                Spacer(Modifier.weight(1f))
                                Box {
                                    AlbumIcon("More options for " + album.title, R.drawable.oh_ellipsis_vertical) { singleMenu = true }
                                    ListeningMenu(singleMenu, { singleMenu = false }) {
                                        DropdownMenuItem(text = { Text(language[InterfaceLabel.FullList]) },
                                            leadingIcon = { Icon(painterResource(R.drawable.oh_list), null, Modifier.size(18.dp)) },
                                            onClick = { singleMenu = false; load(tab) })
                                        if (album.playable && player.current != null && station == null) {
                                            DropdownMenuItem(text = { Text(language[InterfaceLabel.QueueAlbum]) },
                                                leadingIcon = { Icon(painterResource(R.drawable.oh_list_plus), null, Modifier.size(18.dp)) },
                                                onClick = { singleMenu = false; if (!busy) adding = player.queueID to album })
                                        }
                                        if (group != null && group !in receipts && pickActions.isNotEmpty()) {
                                            DropdownMenuItem(text = { Text(language[InterfaceLabel.MorePick]) },
                                                leadingIcon = { Icon(painterResource(R.drawable.oh_sliders_horizontal), null, Modifier.size(18.dp)) },
                                                onClick = { singleMenu = false; if (!busy) options = album })
                                        }
                                        if (group != null) {
                                            WebDetail(account.webAlbum(group), "Open album in web app", dropdown = true) { singleMenu = false }
                                        }
                                        DropdownMenuItem(text = { Text(language[InterfaceLabel.Refresh]) },
                                            leadingIcon = { Icon(painterResource(R.drawable.oh_refresh_cw), null, Modifier.size(18.dp)) },
                                            onClick = { singleMenu = false; load(tab, pick = single) })
                                    }
                                }
                            }
                            Text(album.title, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 18.dp),
                                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = lettering, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                    val artistTarget = album.catalogArtist
                    if (artistTarget != null) {
                        TextButton(onClick = { if (!busy) artistPage = 0 to artistTarget }) {
                            Text(album.artist, color = lime, fontSize = 17.sp, textAlign = TextAlign.Center)
                        }
                    } else if (album.artist.isNotBlank()) {
                        Text(album.artist, Modifier.padding(top = 8.dp, bottom = 4.dp), color = lime, fontSize = 17.sp, textAlign = TextAlign.Center)
                    }
                    if (statusText.isNotBlank()) Text(statusText, color = muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (group != null && group !in receipts && pickActions.isNotEmpty()) {
                            AlbumIcon(language[InterfaceLabel.MorePick] + " for " + album.title, R.drawable.oh_sliders_horizontal) {
                                if (!busy) options = album
                            }
                        }
                        if (album.playable) {
                            PrimaryButton(onClick = {
                                if (busy) return@PrimaryButton
                                val request = player.requestPlay()
                                runAction("Couldn’t start this album.") {
                                    val local = account.weeklyPin(album)
                                    val tracks = account.open(local)
                                    require(tracks.tracks.isNotEmpty())
                                    kotlin.coroutines.coroutineContext.ensureActive()
                                    if (!player.acceptPlay(request)) return@runAction
                                    player.play(tracks.tracks, 0, BrowseSource(Destination.Discover, local).continuation(tracks.next))
                                    (played ?: close)()
                                }
                            }, modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 128.dp),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
                                Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(language[InterfaceLabel.PlayAlbum], fontWeight = FontWeight.Bold)
                            }
                        } else if (previewItem != null) {
                            PrimaryButton(onClick = {
                                if (!busy && player.preview.open(previewItem, album)) sampling = previewItem
                            }, modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 128.dp),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
                                Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(language[InterfaceLabel.PreviewMusic], fontWeight = FontWeight.Bold)
                            }
                        }
                        if (album.playable && previewItem != null) {
                            val previewLabel = language[InterfaceLabel.PreviewMusic] + " " + album.title + " · " + album.artist
                            IconButton(onClick = {
                                if (!busy && player.preview.open(previewItem, album)) sampling = previewItem
                            }) {
                                Box(Modifier.size(44.dp).background(phoneRaised, androidx.compose.foundation.shape.CircleShape),
                                    contentAlignment = Alignment.Center) {
                                    Icon(painterResource(R.drawable.oh_headphones), previewLabel, Modifier.size(20.dp), tint = lettering)
                                }
                            }
                        }
                        if (group != null && tab != WeeklyTab.Past && group !in receipts && (album.canSave || album.saved)) {
                            AlbumIcon(if (album.saved) language[InterfaceLabel.RemoveLater] else language[InterfaceLabel.SaveLater],
                                R.drawable.oh_bookmark, active = album.saved) {
                                runAction("Couldn’t confirm this change. Refresh Later to check.", true) {
                                    account.setLater(album, !album.saved)
                                    page = page?.afterLater(tab, group, !album.saved)
                                    message = if (album.saved) language[InterfaceLabel.RemovedLater] else language[InterfaceLabel.SavedLater]
                                }
                            }
                        }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    message?.let { Text(it, color = lime, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center) }
                }
            }
            if (reason.isNotBlank() || group != null) item("discover-reason") {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = panel,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(language[InterfaceLabel.WhyPick], fontWeight = FontWeight.Bold, color = lettering)
                        if (reason.isNotBlank()) Text(reason, color = muted, style = MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (group != null) {
                                SecondaryButton(onClick = {
                                    if (group in explanations) explanations = explanations - group
                                    else runAction("Couldn’t load more details.") {
                                        val text = account.pickReason(album)
                                        explanations = explanations + (group to text)
                                    }
                                }) { Text(if (group in explanations) language[InterfaceLabel.LessPick] else "More about this pick") }
                            }
                            explanations[group]?.seeds?.takeIf { it.isNotEmpty() }?.let { seeds ->
                                SecondaryButton(onClick = { if (!busy) taste = seeds }) {
                                    Text(language[InterfaceLabel.TuneArtists])
                                }
                            }
                        }
                    }
                }
            }
            item("discover-links") {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (album.playable) {
                        DiscoverDetailRow(R.drawable.oh_library_big, language[InterfaceLabel.ViewAlbum],
                            "Open tracks, ratings, and offline downloads",
                            description = language[InterfaceLabel.ViewAlbum] + " · " + album.title + " · " + album.artist) {
                            runAction("Couldn’t find this album in your library. Refresh your picks and try again.") {
                                val pin = account.weeklyPin(album)
                                kotlin.coroutines.coroutineContext.ensureActive()
                                close()
                                open(pin)
                            }
                        }
                    }
                    album.detailsItem()?.let { item ->
                        DiscoverDetailRow(R.drawable.oh_disc_3,
                            if (album.playable) language[InterfaceLabel.Editions] else "Tracks & editions",
                            if (album.playable) "Browse editions and release notes" else "View track list, editions, and request options") {
                            singleDetails = item to album
                            scope.launch { account.reportOpened(album) }
                        }
                    }
                    album.catalogArtist?.let { artist ->
                        DiscoverDetailRow(R.drawable.oh_user_round, "More by " + artist.name,
                            "View discography, top albums, and artist radio") {
                            if (!busy) artistPage = 0 to artist
                        }
                    }
                }
            }
        }
        return
    }
    if (television) FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key(language[InterfaceLabel.Back], click = ::back)
        if (single == null) Box(Modifier.align(Alignment.CenterVertically).weight(1f)) { Heading(language[InterfaceLabel.Discover]) }
        else Spacer(Modifier.weight(1f))
        if (single != null) Key(language[InterfaceLabel.FullList]) { load(tab) }
        Key(language[InterfaceLabel.Refresh]) { load(tab, pick = single) }
    } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = ::back)
        Text(language[InterfaceLabel.Discover], Modifier.weight(1f), color = lime, fontWeight = FontWeight.Bold,
            fontSize = 23.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        PhoneIcon(language[InterfaceLabel.Refresh], R.drawable.oh_refresh_cw) { load(tab, pick = single) }
    }
    if (television) {
        FlowRow(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (section in WeeklyTab.entries) if (section != WeeklyTab.Kept) {
                Key(language[section.title], tab == section) { load(section) }
            }
            Box(Modifier.focusRequester(answersButton)) {
                Key(language[InterfaceLabel.Answers]) { review() }
            }
        }
        LaunchedEffect(restoreAnswers) {
            if (restoreAnswers) { answersButton.requestFocus(); restoreAnswers = false }
        }
    } else {
        FlowRow(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            var choosing by remember { mutableStateOf(false) }
            Box(Modifier.align(Alignment.CenterVertically)) {
                SecondaryButton(onClick = { choosing = true }) {
                    Text(language[tab.title])
                    Spacer(Modifier.width(6.dp))
                    Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(18.dp))
                }
                ListeningMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                    for (section in WeeklyTab.entries) if (section != WeeklyTab.Kept) {
                        DropdownMenuItem(text = { Text(language[section.title]) }, onClick = {
                            choosing = false
                            load(section)
                        }, trailingIcon = {
                            if (tab == section) Icon(painterResource(R.drawable.oh_check), null, Modifier.size(18.dp))
                        })
                    }
                }
            }
            SecondaryButton(onClick = { review() }, shape = RoundedCornerShape(12.dp)) {
                Text(language[InterfaceLabel.Answers])
            }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it, color = muted) }
    if (tab == WeeklyTab.Past && single == null) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.focusRequester(filterButton)) {
                if (television) Key(language[InterfaceLabel.PickFilter]) { if (!busy) editing = true }
                else SecondaryButton(onClick = { if (!busy) editing = true }, shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    Icon(painterResource(R.drawable.oh_filter), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(language[InterfaceLabel.PickFilter])
                }
            }
            LaunchedEffect(restoreFilter) {
                if (restoreFilter) { filterButton.requestFocus(); restoreFilter = false }
            }
            Text(applied.label(language), color = lime, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
    val current = page ?: return
    val week = tab == WeeklyTab.Week && single == null
    val summary = if (week) current.summary(language, receipts.keys) else current.note
    if (summary.isNotEmpty()) Text(summary, color = muted)
    if (current.albums.isEmpty() && single == null && tab == WeeklyTab.Past)
        Text(if (applied == PastFilter()) language[InterfaceLabel.NoPastWeeks] else language[InterfaceLabel.NoMatchingPicks], color = muted)
    else if (current.albums.isEmpty() && current.note.isEmpty()) Text(language[InterfaceLabel.NoWeeklyAlbums], color = muted)
    LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(if (television) 16.dp else 12.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
        if (week && current.albums.isEmpty()) item {
            val entry = remember { FocusRequester() }
            Box(Modifier.focusRequester(entry)) {
                if (television) Key(language[InterfaceLabel.AddDiscoverArtist]) { if (!busy) addingArtist = true }
                else PrimaryButton(onClick = { if (!busy) addingArtist = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(language[InterfaceLabel.AddDiscoverArtist], fontWeight = FontWeight.Bold)
                }
            }
            LaunchedEffect(Unit) {
                if (restoreArtistButton) { entry.requestFocus(); restoreArtistButton = false }
            }
        }
        itemsIndexed(current.albums) { index, album ->
            val group = album.group
            if (album.heading.isNotBlank() && current.albums.getOrNull(index - 1)?.heading != album.heading)
                Heading(album.heading)
            val openOwnedAlbum: () -> Unit = {
                runAction("Couldn’t find this album in your library. Refresh your picks and try again.") {
                    val pin = account.weeklyPin(album)
                    kotlin.coroutines.coroutineContext.ensureActive()
                    close()
                    open(pin)
                }
            }
            val playOwnedAlbum: () -> Unit = {
                if (!busy) {
                    val request = player.requestPlay()
                    runAction("Couldn’t start this album.") {
                        val local = account.weeklyPin(album)
                        val tracks = account.open(local)
                        require(tracks.tracks.isNotEmpty())
                        kotlin.coroutines.coroutineContext.ensureActive()
                        if (!player.acceptPlay(request)) return@runAction
                        player.play(tracks.tracks, 0, BrowseSource(Destination.Discover, local).continuation(tracks.next))
                        (played ?: close)()
                    }
                }
            }
            if (!television) {
                val listeningAlong by player.listeningAlong.collectAsState()
                val previewItem = if (listeningAlong == null) album.expandedSample() else null
                val reason = explanations[group]?.text ?: album.reason
                val pickActions = album.actions(tab).filter { showRequests || it != PickAction.Request }
                Surface(Modifier.fillMaxWidth().pickVisibility(account, album, foreground && sampling == null),
                    shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth().clickable {
                            if (album.playable) openOwnedAlbum()
                            else album.detailsItem()?.let { details ->
                                scope.launch { account.reportOpened(album) }
                                singleDetails = details to album
                            }
                        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val size = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp))
                            if (album.local != null) Cover(account, requireNotNull(album.local).id, size)
                            else if (group != null) Cover(account, "", size, tile = "group:$group")
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(album.title, color = lettering, style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val sub = listOf(album.artist, receipts[group] ?: album.status(language))
                                    .filter(String::isNotBlank).joinToString(" · ")
                                if (sub.isNotBlank()) Text(sub, color = lime, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                        }
                        if (reason.isNotBlank()) Text(reason, color = muted, style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (album.playable) {
                                PrimaryButton(onClick = playOwnedAlbum, modifier = Modifier.heightIn(min = 42.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                    Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(language[InterfaceLabel.PlayAlbum], fontWeight = FontWeight.Bold)
                                }
                                SecondaryButton(onClick = openOwnedAlbum,
                                    modifier = Modifier.semantics { contentDescription = language[InterfaceLabel.ViewAlbum] + " · " + album.title + " · " + album.artist },
                                    shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(language[InterfaceLabel.ViewAlbum])
                                }
                                if (player.current != null && station == null) {
                                    SecondaryButton(onClick = { if (!busy) adding = player.queueID to album },
                                        shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                        Text(language[InterfaceLabel.QueueAlbum])
                                    }
                                }
                            } else if (previewItem != null) {
                                val label = language[InterfaceLabel.PreviewMusic]
                                PrimaryButton(onClick = { if (!busy && player.preview.open(previewItem, album)) sampling = previewItem },
                                    modifier = Modifier.heightIn(min = 42.dp).semantics { contentDescription = label + " " + album.title + " · " + album.artist },
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                    Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(label, fontWeight = FontWeight.Bold)
                                }
                            }
                            if (album.playable && previewItem != null) {
                                val label = language[InterfaceLabel.PreviewMusic]
                                SecondaryButton(onClick = { if (!busy && player.preview.open(previewItem, album)) sampling = previewItem },
                                    modifier = Modifier.semantics { contentDescription = label + " " + album.title + " · " + album.artist },
                                    shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                    Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(label)
                                }
                            }
                            album.detailsItem()?.let { details ->
                                SecondaryButton(onClick = {
                                    scope.launch { account.reportOpened(album) }
                                    singleDetails = details to album
                                }, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(if (album.playable) language[InterfaceLabel.Editions] else language[InterfaceLabel.Details])
                                }
                            }
                            album.catalogArtist?.let { artist ->
                                SecondaryButton(onClick = { if (!busy) artistPage = index to artist },
                                    modifier = Modifier.semantics { contentDescription = language[InterfaceLabel.MiniArtist] + " · " + artist.name + " · " + album.title },
                                    shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(language[InterfaceLabel.MiniArtist])
                                }
                            }
                            if (group != null) {
                                SecondaryButton(onClick = {
                                    if (group in explanations) explanations = explanations - group
                                    else runAction("Couldn’t load more details.") {
                                        val text = account.pickReason(album)
                                        explanations = explanations + (group to text)
                                    }
                                }, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(if (group in explanations) language[InterfaceLabel.LessPick] else language[InterfaceLabel.WhyPick])
                                }
                                explanations[group]?.seeds?.takeIf { it.isNotEmpty() }?.let { seeds ->
                                    SecondaryButton(onClick = { if (!busy) taste = seeds },
                                        shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                        Text(language[InterfaceLabel.TuneArtists])
                                    }
                                }
                                if (group !in receipts && pickActions.isNotEmpty()) {
                                    SecondaryButton(onClick = { if (!busy) options = album },
                                        shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                        Text(language[InterfaceLabel.MorePick])
                                    }
                                }
                                if (tab != WeeklyTab.Past && group !in receipts && (album.canSave || album.saved)) {
                                    SecondaryButton(onClick = {
                                        runAction("Couldn’t confirm this change. Refresh Later to check.", true) {
                                            account.setLater(album, !album.saved)
                                            page = current.afterLater(tab, group, !album.saved)
                                            message = if (album.saved) language[InterfaceLabel.RemovedLater] else language[InterfaceLabel.SavedLater]
                                        }
                                    }, shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                        Text(if (album.saved) language[InterfaceLabel.RemoveLater] else language[InterfaceLabel.SaveLater])
                                    }
                                }
                            }
                        }
                    }
                }
                return@itemsIndexed
            }
            Column(Modifier.focusable(television && album.local == null && group == null && album.sampleItem() == null),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.pickVisibility(account, album, foreground && sampling == null), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val size = Modifier.size(if (television) 90.dp else 56.dp)
                    if (album.local != null) Cover(account, requireNotNull(album.local).id, size)
                    else if (group != null) Cover(account, "", size, tile = "group:$group")
                    Column(Modifier.weight(1f)) {
                        Text(album.title, fontWeight = FontWeight.Bold)
                        Text(listOf(album.artist, receipts[group] ?: album.status(language)).filter(String::isNotBlank).joinToString(" · "), color = lime)
                    }
                }
                val reason = explanations[group]?.text ?: album.reason
                if (reason.isNotBlank()) Text(reason, color = muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (album.playable) {
                        LabeledKey(language[InterfaceLabel.ViewAlbum], language[InterfaceLabel.ViewAlbum] + " · " + album.title + " · " + album.artist, click = openOwnedAlbum)
                        Key(language[InterfaceLabel.PlayAlbum], click = playOwnedAlbum)
                        if (player.current != null && station == null) Key(language[InterfaceLabel.QueueAlbum]) {
                            if (!busy) adding = player.queueID to album
                        }
                    }
                    album.detailsItem()?.let {
                        CatalogDetails(account, player, it, television, expired, album,
                            label = if (album.playable) language[InterfaceLabel.Editions] else language[InterfaceLabel.Details])
                    }
                    if (player.listeningAlong.collectAsState().value == null) album.expandedSample()?.let { item ->
                        val label = language[InterfaceLabel.PreviewMusic]
                        LabeledKey(label, label + " " + album.title + " · " + album.artist) {
                            if (!busy && player.preview.open(item, album)) sampling = item
                        }
                    }
                    album.catalogArtist?.let { artist ->
                        val target = remember { FocusRequester() }
                        Box(Modifier.focusRequester(target)) {
                            LabeledKey(language[InterfaceLabel.MiniArtist], language[InterfaceLabel.MiniArtist] + " · " + artist.name + " · " + album.title) {
                                if (!busy) artistPage = index to artist
                            }
                        }
                        if (returnToArtist == index) LaunchedEffect(target) {
                            target.requestFocus()
                            returnToArtist = null
                        }
                    }
                    if (group != null) {
                        Key(if (group in explanations) language[InterfaceLabel.LessPick] else language[InterfaceLabel.WhyPick]) {
                            if (group in explanations) explanations = explanations - group
                            else runAction("Couldn’t load more details.") {
                                val text = account.pickReason(album)
                                explanations = explanations + (group to text)
                            }
                        }
                        explanations[group]?.seeds?.takeIf { it.isNotEmpty() }?.let { seeds ->
                            Key(language[InterfaceLabel.TuneArtists]) { if (!busy) taste = seeds }
                        }
                        if (group !in receipts && album.actions(tab).filter { showRequests || it != PickAction.Request }.isNotEmpty())
                            Key(language[InterfaceLabel.MorePick]) { if (!busy) options = album }
                        if (tab != WeeklyTab.Past && group !in receipts && (album.canSave || album.saved)) Key(if (album.saved) language[InterfaceLabel.RemoveLater] else language[InterfaceLabel.SaveLater]) {
                            runAction("Couldn’t confirm this change. Refresh Later to check.", true) {
                                account.setLater(album, !album.saved)
                                page = current.afterLater(tab, group, !album.saved)
                                message = if (album.saved) language[InterfaceLabel.RemovedLater] else language[InterfaceLabel.SavedLater]
                            }
                        }
                    }
                }
                HorizontalDivider(color = muted.copy(alpha = 0.2f))
            }
        }
        current.next?.let { cursor ->
            item {
                if (television) Key(language[InterfaceLabel.LoadMore]) { load(tab, cursor) }
                else SecondaryButton(onClick = { load(tab, cursor) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) { Text(language[InterfaceLabel.LoadMore]) }
            }
        }
    }
}

@Composable
private fun DiscoverDetailRow(icon: Int, title: String, subtitle: String, description: String? = null, click: () -> Unit) {
    Surface(onClick = click, modifier = Modifier.fillMaxWidth().then(
        if (description != null) Modifier.semantics { contentDescription = description } else Modifier
    ), shape = RoundedCornerShape(12.dp), color = panel,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = lime)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, color = lettering, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
        }
    }
}
