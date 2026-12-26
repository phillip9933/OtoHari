package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
private fun ConfirmPreference(decision: Decision?, cancel: () -> Unit, submit: (Decision) -> Unit) {
    val language = LocalLanguage.current.active
    decision ?: return
    AlertDialog(onDismissRequest = cancel, title = { Text(decision.label) }, text = { Text(decision.effect) },
        confirmButton = { Key(decision.label) { submit(decision) } },
        dismissButton = { Key(language[InterfaceLabel.Cancel], click = cancel) })
}

// Retain only the displayed heart for this artist, never the full list or a permission to edit.
internal data class ArtistLovePreview(val id: String, val loved: Boolean)

@Composable
internal fun LovedArtistButton(
    account: DroppedNeedle.Session, artist: CatalogArtist, expired: () -> Unit, compact: Boolean = false,
    lastLove: MutableState<ArtistLovePreview?>? = null, returnPreview: Boolean = false
) {
    val language = LocalLanguage.current.active
    if (!artist.canLove) return
    key(account, artist.id) {
        var current by remember { mutableStateOf<LovedArtists?>(null) }
        var decision by remember { mutableStateOf<Decision?>(null) }
        var saving by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }
        var reload by remember { mutableIntStateOf(0) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(reload, returnPreview) {
            if (returnPreview) return@LaunchedEffect
            try {
                val rows = account.lovedArtists()
                ensureActive()
                current = rows
                if (lastLove != null) {
                    val loved = rows[artist.id] != null
                    lastLove.value = if (loved || !rows.full) ArtistLovePreview(artist.id, loved) else null
                }
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { current = null; lastLove?.value = null }
        }
        val list = current
        val previous = list?.get(artist.id)
        if (saving) Text("Saving…")
        else if (compact && (returnPreview || list == null)) {
            lastLove?.value?.takeIf { it.id == artist.id }?.let { preview ->
                SubpageCircleButton(
                    language[if (preview.loved) InterfaceLabel.DiscoverLoved else InterfaceLabel.DiscoverLove],
                    if (preview.loved) R.drawable.oh_heart_filled else R.drawable.oh_heart,
                    active = preview.loved, enabled = false
                ) {}
            }
        } else if (list != null && (previous != null || !list.full)) {
            val label = if (previous == null) language[InterfaceLabel.DiscoverLove] else language[InterfaceLabel.DiscoverLoved]
            val toggle = {
                decision = if (previous == null) Decision(language[InterfaceLabel.DiscoverLove], artist.name + "\n\n" + language[InterfaceLabel.DiscoverLoveEffect]) {
                    account.loveArtist(artist)
                } else Decision(language[InterfaceLabel.DiscoverRemove], previous.name + "\n\n" + language[InterfaceLabel.DiscoverRemoveQuestion]) {
                    account.removeLovedArtist(previous)
                }
            }
            if (compact) AlbumIcon(label, if (previous == null) R.drawable.oh_heart else R.drawable.oh_heart_filled,
                active = previous != null, click = toggle)
            else Key(label, previous != null, toggle)
        } else if (list?.full == true) Text("Artists you love is full · " + list.limit, color = muted)
        if (message.isNotBlank()) Text(message, color = muted)
        ConfirmPreference(decision, { decision = null }) { action ->
            decision = null
            if (saving) return@ConfirmPreference
            saving = true
            lastLove?.value = null
            current = null
            message = ""
            scope.launch {
                try { action.send() }
                catch (e: CancellationException) { throw e }
                catch (_: SessionExpired) { expired() }
                catch (_: AnswerChanged) { message = language[InterfaceLabel.DiscoverChanged] }
                catch (_: Exception) { message = language[InterfaceLabel.DiscoverUncertain] }
                finally { saving = false; reload++ }
            }
        }
    }
}

@Composable
internal fun ColumnScope.DiscoverChoicesScreen(
    account: DroppedNeedle.Session, initial: String, television: Boolean, expired: () -> Unit,
    artistsOnly: Boolean = false, close: () -> Unit
) {
    val language = LocalLanguage.current.active
    var choices by remember { mutableStateOf<DiscoverChoices?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var writing by remember { mutableStateOf(false) }
    var decision by remember { mutableStateOf<Decision?>(null) }
    var searching by remember { mutableStateOf(artistsOnly) }
    val scope = rememberCoroutineScope()
    fun back() { if (!writing) { if (searching && !artistsOnly) searching = false else close() } }
    BackHandler { back() }
    LaunchedEffect(revision) {
        loading = true
        try {
            val result = account.discoverChoices(artistsOnly)
            ensureActive()
            choices = result
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { choices = null }
        finally { loading = false }
    }
    ConfirmPreference(decision, { decision = null }) { action ->
        decision = null
        if (writing || loading) return@ConfirmPreference
        writing = true
        searching = artistsOnly
        choices = null
        scope.launch {
            try {
                action.send()
                notice = language[InterfaceLabel.DiscoverSaved]
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: AnswerChanged) { notice = language[InterfaceLabel.DiscoverChanged] }
            catch (_: Exception) { notice = language[InterfaceLabel.DiscoverUncertain] }
            finally { writing = false; revision++ }
        }
    }
    val entry = remember { FocusRequester() }
    val titleText = if (searching) "Artists you love" else HomeShelf.Told.title
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.focusRequester(entry)) { Key(language[InterfaceLabel.Back]) { back() } }
            LaunchedEffect(searching) { entry.requestFocus() }
            Text(titleText, Modifier.weight(1f), color = lime)
            if (!writing && (!searching || artistsOnly) && !loading) Key(language[InterfaceLabel.Refresh]) { notice = ""; revision++ }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text(titleText, Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!writing && (!searching || artistsOnly) && !loading) {
                PhoneIcon(language[InterfaceLabel.Refresh], R.drawable.oh_refresh_cw) { notice = ""; revision++ }
            }
        }
    }
    if (notice.isNotEmpty()) Text(notice, color = muted)
    if (writing || loading) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val page = choices
    if (page == null) { Text("Couldn’t load Discover preferences. Check your connection or server version.", color = muted); return }
    val loved = page.loved
    if (searching && loved != null) {
        if (loved.full) Text("Artists you love is full · " + loved.limit, color = muted)
        else LoveSearch(account, loved, television, expired, if (television) entry else null) { decision = it }
        return
    }
    val rows = remember(page, initial) { page.ordered(initial) }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 4.dp else 10.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Suggestions reflect these choices on your DroppedNeedle account.", color = muted, style = MaterialTheme.typography.bodyMedium)
                if (page.note.isNotEmpty()) Text(page.note, color = muted, style = MaterialTheme.typography.bodySmall)
                if (loved != null) {
                    if (television) {
                        Text("Artists you love · " + loved.items.size + " / " + loved.limit)
                        if (!loved.full) Key("Add artist") { searching = true }
                    } else {
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text("Artists you love", color = lettering, fontWeight = FontWeight.SemiBold)
                                    Text("${loved.items.size} / ${loved.limit}", color = muted, style = MaterialTheme.typography.bodySmall)
                                }
                                if (!loved.full) PrimaryButton(onClick = { searching = true },
                                    modifier = Modifier.heightIn(min = 42.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                    Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Add artist", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                if (rows.isEmpty()) Text("No saved preferences here yet.", color = muted)
            }
        }
        itemsIndexed(rows) { i, row ->
            if (i == 0 || rows[i - 1].section != row.section) Heading(row.section)
            if (television) {
                RequestRow(!row.editable) {
                    Text(row.title, style = MaterialTheme.typography.titleMedium)
                    if (row.subtitle.isNotBlank()) Text(row.subtitle, color = muted)
                    if (row.editable) Key(row.action) {
                        decision = Decision(row.action, row.title + "\n" + row.subtitle + "\n\n" + row.explanation) {
                            account.undoChoice(row)
                        }
                    }
                }
                HorizontalDivider()
            } else {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(row.title, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (row.subtitle.isNotBlank()) Text(row.subtitle, color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                        if (row.editable) SecondaryButton(onClick = {
                            decision = Decision(row.action, row.title + "\n" + row.subtitle + "\n\n" + row.explanation) {
                                account.undoChoice(row)
                            }
                        }, shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text(row.action) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.LoveSearch(account: DroppedNeedle.Session, loved: LovedArtists, television: Boolean, expired: () -> Unit, back: FocusRequester?, confirm: (Decision) -> Unit) {
    val language = LocalLanguage.current.active
    var query by remember { mutableStateOf("") }
    var matches by remember { mutableStateOf<CatalogMatches?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun submit() {
        if (loading || query.trim().length < 2) return
        loading = true
        failed = false
        matches = null
        scope.launch {
            try { matches = account.suggestLovedArtists(query) }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { failed = true }
            finally { loading = false }
        }
    }
    Text("DroppedNeedle may send your search to MusicBrainz.", color = muted, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query, { query = it; matches = null; failed = false },
            Modifier.weight(1f).onPreviewKeyEvent { event ->
                // The single-line editor otherwise consumes D-pad Up as a caret movement.
                if (back == null || event.key != Key.DirectionUp) false
                else {
                    if (event.type == KeyEventType.KeyDown) back.requestFocus()
                    true
                }
            },
            enabled = !loading, singleLine = true, shape = RoundedCornerShape(12.dp),
            label = { Text("Artist name · 2 or more characters") })
        if (television) Key("Search", click = ::submit)
        else PrimaryButton(onClick = ::submit, enabled = !loading && query.trim().length >= 2,
            modifier = Modifier.heightIn(min = 52.dp)) {
            Text("Search", fontWeight = FontWeight.Bold)
        }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failed) Text("Search unavailable. Try again.", color = muted)
    val result = matches ?: return
    if (result.incomplete) Text("Some results are unavailable.", color = muted)
    val candidates = result.artists
    if (candidates.isEmpty()) Text("No matching artists.", color = muted)
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 4.dp else 10.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
        items(candidates, key = { it.id }) { artist ->
            val included = loved[artist.id] != null
            if (television) {
                RequestRow(included) {
                    Text(artist.name, style = MaterialTheme.typography.titleMedium)
                    if (artist.detail.isNotBlank()) Text(artist.detail, color = muted)
                    if (included) Text(language[InterfaceLabel.DiscoverAlreadyLoved], color = lime)
                    else Key(language[InterfaceLabel.DiscoverLove]) {
                        confirm(Decision(language[InterfaceLabel.DiscoverLove], artist.name + "\n" + artist.detail + "\n\n" + language[InterfaceLabel.DiscoverLoveEffect]) {
                            account.loveArtist(artist)
                        })
                    }
                }
                HorizontalDivider()
            } else {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(artist.name, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (artist.detail.isNotBlank()) Text(artist.detail, color = muted, style = MaterialTheme.typography.bodySmall)
                            if (included) Text(language[InterfaceLabel.DiscoverAlreadyLoved], color = lime, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        }
                        if (!included) PrimaryButton(onClick = {
                            confirm(Decision(language[InterfaceLabel.DiscoverLove], artist.name + "\n" + artist.detail + "\n\n" + language[InterfaceLabel.DiscoverLoveEffect]) {
                                account.loveArtist(artist)
                            })
                        }, modifier = Modifier.heightIn(min = 42.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                            Text(language[InterfaceLabel.DiscoverLove], fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.RecommendationFeedback(
    account: DroppedNeedle.Session, pick: Recommendation, television: Boolean,
    expired: () -> Unit, close: (Boolean) -> Unit
) {
    val language = LocalLanguage.current.active
    var review by remember { mutableStateOf<RecommendationReview?>(null) }
    var reason by remember { mutableStateOf<PickReason?>(null) }
    var explaining by remember { mutableStateOf(false) }
    var noDetails by remember { mutableStateOf(false) }
    var tune by remember { mutableStateOf<List<TasteArtist>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var writing by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var decision by remember { mutableStateOf<Decision?>(null) }
    val scope = rememberCoroutineScope()
    fun back() { if (!writing) close(refresh) }
    BackHandler { back() }
    tune?.let { seeds ->
        Taste(account, seeds, television, expired) { tune = null; refresh = true; revision++ }
        return
    }
    LaunchedEffect(explaining) {
        if (!explaining) return@LaunchedEffect
        try {
            val loaded = account.pickReason(pick)
            ensureActive()
            reason = loaded
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { noDetails = true }
        finally { explaining = false }
    }
    LaunchedEffect(revision) {
        loading = true
        try {
            val latest = account.reviewRecommendation(pick)
            ensureActive()
            review = latest
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { review = null }
        finally { loading = false }
    }
    ConfirmPreference(decision, { decision = null }) { action ->
        decision = null
        if (writing || loading) return@ConfirmPreference
        writing = true
        refresh = true
        review = null
        notice = ""
        scope.launch {
            try {
                action.send()
                notice = language[InterfaceLabel.DiscoverSaved]
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: AnswerChanged) { notice = language[InterfaceLabel.DiscoverChanged] }
            catch (_: Exception) { notice = language[InterfaceLabel.DiscoverUncertain] }
            finally { loading = true; writing = false; revision++ }
        }
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!writing) Key(if (refresh) language[InterfaceLabel.DiscoverDone] else language[InterfaceLabel.Back], click = ::back)
            Text(language[InterfaceLabel.DiscoverFeedback], color = lime)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!writing) AlbumIcon(if (refresh) language[InterfaceLabel.DiscoverDone] else language[InterfaceLabel.Back],
                if (refresh) R.drawable.oh_check else R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text(language[InterfaceLabel.DiscoverFeedback], Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(top = 10.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current),
        verticalArrangement = Arrangement.spacedBy(if (television) 20.dp else 12.dp)) {
        item {
            if (television) {
                Text(pick.title, style = MaterialTheme.typography.titleLarge)
                Text(pick.artist, color = muted)
                if (notice.isNotEmpty()) Text(notice, color = lime)
            } else {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(pick.title, color = lettering, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(pick.artist, color = muted, style = MaterialTheme.typography.bodyMedium)
                        if (notice.isNotEmpty()) Text(notice, Modifier.padding(top = 4.dp), color = lime, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        val current = review
        if (current?.legacy == false && !loading && !writing) item {
            val explanation = reason
            when {
                explaining -> Text(language[InterfaceLabel.CheckPick], color = muted)
                explanation == null -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (noDetails) Text(language[InterfaceLabel.PickNoDetails], color = muted)
                        val label = if (noDetails) language[InterfaceLabel.PickRetryDetails] else language[InterfaceLabel.WhyAlbum]
                        if (television) Key(label) { explaining = true }
                        else SecondaryButton(onClick = { explaining = true }, shape = RoundedCornerShape(12.dp)) {
                            Icon(painterResource(R.drawable.oh_info), null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(label)
                        }
                    }
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(explanation.text, color = muted)
                        if (explanation.seeds.isNotEmpty()) {
                            if (television) Key(language[InterfaceLabel.TuneArtists]) { tune = explanation.seeds }
                            else SecondaryButton(onClick = { tune = explanation.seeds }, shape = RoundedCornerShape(12.dp)) {
                                Text(language[InterfaceLabel.TuneArtists])
                            }
                        }
                    }
                }
            }
        }
        when {
            loading || writing -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            current == null -> item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(language[InterfaceLabel.PickReviewFailed], color = muted)
                    if (television) Key(language[InterfaceLabel.Retry]) { revision++ }
                    else SecondaryButton(onClick = { revision++ }, shape = RoundedCornerShape(12.dp)) { Text(language[InterfaceLabel.Retry]) }
                }
            }
            current.previous.isNotEmpty() -> items(current.previous) { answer ->
                val summary = answer.title + " · " + (answer.label(language) ?: language[InterfaceLabel.ManagedByDN])
                if (television) {
                    Text(summary)
                    if (answer.label(language) != null) Key(language[InterfaceLabel.UndoAnswer]) {
                        decision = Decision(language[InterfaceLabel.UndoAnswer], language[InterfaceLabel.RemovePickQuestion] + "\n\n" + answer.title) {
                            account.undoAnswer(answer)
                        }
                    }
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(summary, Modifier.weight(1f), color = lettering)
                            if (answer.label(language) != null) SecondaryButton(onClick = {
                                decision = Decision(language[InterfaceLabel.UndoAnswer], language[InterfaceLabel.RemovePickQuestion] + "\n\n" + answer.title) {
                                    account.undoAnswer(answer)
                                }
                            }, shape = RoundedCornerShape(10.dp)) { Text(language[InterfaceLabel.UndoAnswer]) }
                        }
                    }
                }
            }
            current.actions.isEmpty() -> item { Text(language[InterfaceLabel.HideNeedsArtist], color = muted) }
            else -> {
                item { Text(language[InterfaceLabel.DiscoverScope], color = muted, style = MaterialTheme.typography.bodySmall) }
                items(current.actions) { action ->
                    val choose: () -> Unit = {
                        val target = if (action == PickAction.Artist) pick.artist else pick.title + " · " + pick.artist
                        decision = Decision(language[action.title], target + "\n\n" + language[InterfaceLabel.SavePickQuestion]) {
                            account.answerRecommendation(current, action)
                        }
                    }
                    if (television) Key(language[action.title], click = choose)
                    else Surface(onClick = choose, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(language[action.title], Modifier.weight(1f), color = lettering, fontWeight = FontWeight.SemiBold)
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                        }
                    }
                }
            }
        }
    }
}
