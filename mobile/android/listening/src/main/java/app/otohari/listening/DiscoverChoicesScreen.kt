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

private const val loveEffect = "Use this artist for recommendations on your DroppedNeedle account. Follows and downloads stay unchanged."
private const val stale = "Discover changed elsewhere. Review the latest list before trying again."
private const val uncertain = "Couldn’t confirm this change. Check DroppedNeedle before trying again."

@Composable
private fun ConfirmPreference(decision: Decision?, cancel: () -> Unit, submit: (Decision) -> Unit) {
    decision ?: return
    AlertDialog(onDismissRequest = cancel, title = { Text(decision.label) }, text = { Text(decision.effect) },
        confirmButton = { Key(decision.label) { submit(decision) } },
        dismissButton = { Key("Cancel", click = cancel) })
}

@Composable
internal fun LovedArtistButton(account: DroppedNeedle.Session, artist: CatalogArtist, expired: () -> Unit, compact: Boolean = false) {
    if (!artist.canLove) return
    key(account, artist.id) {
        var current by remember { mutableStateOf<LovedArtists?>(null) }
        var decision by remember { mutableStateOf<Decision?>(null) }
        var saving by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }
        var reload by remember { mutableIntStateOf(0) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(reload) {
            try {
                val rows = account.lovedArtists()
                ensureActive()
                current = rows
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { current = null }
        }
        val list = current
        val previous = list?.get(artist.id)
        if (saving) Text("Saving…")
        else if (list != null && (previous != null || !list.full)) {
            val label = if (previous == null) "Love for Discover" else "♥ Loved for Discover"
            val toggle = {
                decision = if (previous == null) Decision("Love for Discover", artist.name + "\n\n" + loveEffect) {
                    account.loveArtist(artist)
                } else Decision("Remove", previous.name + "\n\nRemove from Artists you love on your DN account?") {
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
            current = null
            message = ""
            scope.launch {
                try { action.send() }
                catch (e: CancellationException) { throw e }
                catch (_: SessionExpired) { expired() }
                catch (_: AnswerChanged) { message = stale }
                catch (_: Exception) { message = uncertain }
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
                notice = "Saved to your DroppedNeedle account."
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: AnswerChanged) { notice = stale }
            catch (_: Exception) { notice = uncertain }
            finally { writing = false; revision++ }
        }
    }
    val entry = remember { FocusRequester() }
    val titleText = if (searching) "Artists you love" else HomeShelf.Told.title
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.focusRequester(entry)) { Key("Back") { back() } }
            LaunchedEffect(searching) { entry.requestFocus() }
            Text(titleText, Modifier.weight(1f), color = lime)
            if (!writing && (!searching || artistsOnly) && !loading) Key("Refresh") { notice = ""; revision++ }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text(titleText, Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!writing && (!searching || artistsOnly) && !loading) {
                PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { notice = ""; revision++ }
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
                    if (included) Text("Already loved", color = lime)
                    else Key("Love for Discover") {
                        confirm(Decision("Love for Discover", artist.name + "\n" + artist.detail + "\n\n" + loveEffect) {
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
                            if (included) Text("Already loved", color = lime, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        }
                        if (!included) PrimaryButton(onClick = {
                            confirm(Decision("Love for Discover", artist.name + "\n" + artist.detail + "\n\n" + loveEffect) {
                                account.loveArtist(artist)
                            })
                        }, modifier = Modifier.heightIn(min = 42.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                            Text("Love for Discover", fontWeight = FontWeight.Bold)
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
                notice = "Saved to your DroppedNeedle account."
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: AnswerChanged) { notice = stale }
            catch (_: Exception) { notice = uncertain }
            finally { loading = true; writing = false; revision++ }
        }
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!writing) Key(if (refresh) "Done" else "Back", click = ::back)
            Text("Discover feedback", color = lime)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!writing) AlbumIcon(if (refresh) "Done" else "Back",
                if (refresh) R.drawable.oh_check else R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text("Discover feedback", Modifier.weight(1f).semantics { heading() }, color = lettering,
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
                explaining -> Text("Checking this pick…", color = muted)
                explanation == null -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (noDetails) Text("No more details available.", color = muted)
                        val label = if (noDetails) "Retry details" else "Why this album?"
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
                            if (television) Key("Tune artists") { tune = explanation.seeds }
                            else SecondaryButton(onClick = { tune = explanation.seeds }, shape = RoundedCornerShape(12.dp)) {
                                Text("Tune artists")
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
                    Text("Couldn’t check your Discover answers on this server.", color = muted)
                    if (television) Key("Retry") { revision++ }
                    else SecondaryButton(onClick = { revision++ }, shape = RoundedCornerShape(12.dp)) { Text("Retry") }
                }
            }
            current.previous.isNotEmpty() -> items(current.previous) { answer ->
                val summary = answer.title + " · " + (answer.label ?: "Managed in DroppedNeedle")
                if (television) {
                    Text(summary)
                    if (answer.label != null) Key("Undo") {
                        decision = Decision("Undo", "Remove this answer from your DroppedNeedle account?\n\n" + answer.title) {
                            account.undoAnswer(answer)
                        }
                    }
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(summary, Modifier.weight(1f), color = lettering)
                            if (answer.label != null) SecondaryButton(onClick = {
                                decision = Decision("Undo", "Remove this answer from your DroppedNeedle account?\n\n" + answer.title) {
                                    account.undoAnswer(answer)
                                }
                            }, shape = RoundedCornerShape(10.dp)) { Text("Undo") }
                        }
                    }
                }
            }
            current.actions.isEmpty() -> item { Text("This server needs an artist ID to hide an album.", color = muted) }
            else -> {
                item { Text("These choices affect Discover on your DroppedNeedle account.", color = muted, style = MaterialTheme.typography.bodySmall) }
                items(current.actions) { action ->
                    val choose: () -> Unit = {
                        val target = if (action == PickAction.Artist) pick.artist else pick.title + " · " + pick.artist
                        decision = Decision(action.label, target + "\n\nSave this answer to your DroppedNeedle account?") {
                            account.answerRecommendation(current, action)
                        }
                    }
                    if (television) Key(action.label, click = choose)
                    else Surface(onClick = choose, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(action.label, Modifier.weight(1f), color = lettering, fontWeight = FontWeight.SemiBold)
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                        }
                    }
                }
            }
        }
    }
}
