package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Heading(language[InterfaceLabel.PastWeeks])
            OutlinedTextField(draft.query, { draft = draft.copy(query = it); failed = false }, singleLine = true,
                label = { Text(language[InterfaceLabel.PickQuery]) }, modifier = Modifier.fillMaxWidth(), isError = !draft.valid,
                enabled = submission == null)
            if (!draft.valid) Text(language[InterfaceLabel.PickQueryLimit])
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PastAnswer.entries.forEach { answer ->
                    Box(if (answer == applied.answer) Modifier.focusRequester(initialChoice) else Modifier) {
                        val prefix = if (answer == draft.answer) "✓ " else ""
                        Key(prefix + language[answer.title], answer == draft.answer) {
                            if (submission == null) { draft = draft.copy(answer = answer); failed = false }
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { if (television) initialChoice.requestFocus() }
            if (draft.answer == PastAnswer.Kept) Text(language[InterfaceLabel.KeptHint], color = muted)
            if (submission != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) Text(language[InterfaceLabel.FilterFailed], color = MaterialTheme.colorScheme.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (draft.valid) Key(language[InterfaceLabel.ApplyFilter], true) {
                    if (submission == null) submission = draft.copy(query = draft.query.trim())
                }
                Key(language[InterfaceLabel.ResetFilter]) { if (submission == null) submission = PastFilter() }
                Key(language[InterfaceLabel.Cancel], click = ::back)
            }
        }
        return
    }
    answers?.let { rows ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Key(language[InterfaceLabel.Back], click = ::back)
            Text(language[InterfaceLabel.Answers], modifier = Modifier.weight(1f), color = lime, fontWeight = FontWeight.Bold)
            Key(language[InterfaceLabel.Refresh]) { review() }
        }
        Text(language[InterfaceLabel.AnswersAccount], color = muted)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, color = muted) }
        if (rows.none { it.label != null }) Text(language[InterfaceLabel.NoAnswers])
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp)) {
            itemsIndexed(rows) { _, answer ->
                if (answer.label != null) Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(answer.title, fontWeight = FontWeight.Bold)
                        if (answer.target == "album") Text(answer.artist, color = muted)
                        Text(answer.label(language).orEmpty(), color = lime)
                    }
                    LabeledKey(language[InterfaceLabel.UndoAnswer], language[InterfaceLabel.UndoAnswer] + " · " + answer.title) {
                        if (!busy) undo = answer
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
    FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key(language[InterfaceLabel.Back], click = ::back)
        if (single == null) Box(Modifier.align(Alignment.CenterVertically).weight(1f)) { Heading(language[InterfaceLabel.Discover]) }
        else Spacer(Modifier.weight(1f))
        if (single != null) Key(language[InterfaceLabel.FullList]) { load(tab) }
        Key(language[InterfaceLabel.Refresh]) { load(tab, pick = single) }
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
            Key(language[InterfaceLabel.Answers]) { review() }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it, color = muted) }
    if (tab == WeeklyTab.Past && single == null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.focusRequester(filterButton)) {
                Key(language[InterfaceLabel.PickFilter]) { if (!busy) editing = true }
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
    LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 16.dp)) {
        if (week && current.albums.isEmpty()) item {
            val entry = remember { FocusRequester() }
            Box(Modifier.focusRequester(entry)) {
                Key(language[InterfaceLabel.AddDiscoverArtist]) { if (!busy) addingArtist = true }
            }
            LaunchedEffect(Unit) {
                if (restoreArtistButton) { entry.requestFocus(); restoreArtistButton = false }
            }
        }
        itemsIndexed(current.albums) { index, album ->
            val group = album.group
            if (album.heading.isNotBlank() && current.albums.getOrNull(index - 1)?.heading != album.heading)
                Heading(album.heading)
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
                        LabeledKey(language[InterfaceLabel.ViewAlbum], language[InterfaceLabel.ViewAlbum] + " · " + album.title + " · " + album.artist) {
                            runAction("Couldn’t find this album in your library. Refresh your picks and try again.") {
                                val pin = account.weeklyPin(album)
                                kotlin.coroutines.coroutineContext.ensureActive()
                                close()
                                open(pin)
                            }
                        }
                        Key(language[InterfaceLabel.PlayAlbum]) {
                            if (busy) return@Key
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
        current.next?.let { cursor -> item { Key(language[InterfaceLabel.LoadMore]) { load(tab, cursor) } } }
    }
}
