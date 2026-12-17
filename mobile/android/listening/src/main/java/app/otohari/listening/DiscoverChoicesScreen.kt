package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.focusRequester(entry)) { Key("Back") { back() } }
        LaunchedEffect(television, searching) { if (television) entry.requestFocus() }
        Text(if (searching) "Artists you love" else HomeShelf.Told.title, Modifier.weight(1f), color = lime)
        if (!writing && (!searching || artistsOnly) && !loading) Key("Refresh") { notice = ""; revision++ }
    }
    if (notice.isNotEmpty()) Text(notice, color = muted)
    if (writing || loading) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val page = choices
    if (page == null) { Text("Couldn’t load Discover preferences. Check your connection or server version."); return }
    val loved = page.loved
    if (searching && loved != null) {
        if (loved.full) Text("Artists you love is full · " + loved.limit, color = muted)
        else LoveSearch(account, loved, expired, if (television) entry else null) { decision = it }
        return
    }
    val rows = remember(page, initial) { page.ordered(initial) }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            Text("Suggestions reflect these choices on your DroppedNeedle account.", color = muted)
            if (page.note.isNotEmpty()) Text(page.note, color = muted)
            if (loved != null) {
                Text("Artists you love · " + loved.items.size + " / " + loved.limit)
                if (!loved.full) Key("Add artist") { searching = true }
            }
            if (rows.isEmpty()) Text("No saved preferences here yet.")
        }
        itemsIndexed(rows) { i, row ->
            if (i == 0 || rows[i - 1].section != row.section) Heading(row.section)
            RequestRow(television && !row.editable) {
                Text(row.title, style = MaterialTheme.typography.titleMedium)
                if (row.subtitle.isNotBlank()) Text(row.subtitle, color = muted)
                if (row.editable) Key(row.action) {
                    decision = Decision(row.action, row.title + "\n" + row.subtitle + "\n\n" + row.explanation) {
                        account.undoChoice(row)
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun ColumnScope.LoveSearch(account: DroppedNeedle.Session, loved: LovedArtists, expired: () -> Unit, back: FocusRequester?, confirm: (Decision) -> Unit) {
    var query by remember { mutableStateOf("") }
    var matches by remember { mutableStateOf<CatalogMatches?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Text("DroppedNeedle may send your search to MusicBrainz.", color = muted)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(query, { query = it; matches = null; failed = false },
            Modifier.weight(1f).onPreviewKeyEvent { event ->
                // The single-line editor otherwise consumes D-pad Up as a caret movement.
                if (back == null || event.key != Key.DirectionUp) false
                else {
                    if (event.type == KeyEventType.KeyDown) back.requestFocus()
                    true
                }
            },
            enabled = !loading, singleLine = true, label = { Text("Artist name · 2 or more characters") })
        Key("Search") {
            if (loading || query.trim().length < 2) return@Key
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
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failed) Text("Search unavailable. Try again.")
    val result = matches ?: return
    if (result.incomplete) Text("Some results are unavailable.", color = muted)
    val candidates = result.artists
    if (candidates.isEmpty()) Text("No matching artists.")
    LazyColumn(Modifier.weight(1f)) {
        items(candidates, key = { it.id }) { artist ->
            val included = loved[artist.id] != null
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
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!writing) Key(if (refresh) "Done" else "Back", click = ::back)
        Text("Discover feedback", color = lime)
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (television) 20.dp else 12.dp)) {
        item {
            Text(pick.title, style = MaterialTheme.typography.titleLarge)
            Text(pick.artist, color = muted)
            if (notice.isNotEmpty()) Text(notice, color = lime)
        }
        val current = review
        if (current?.legacy == false && !loading && !writing) item {
            val explanation = reason
            when {
                explaining -> Text("Checking this pick…", color = muted)
                explanation == null -> {
                    if (noDetails) Text("No more details available.", color = muted)
                    Key(if (noDetails) "Retry details" else "Why this album?") { explaining = true }
                }
                else -> {
                    Text(explanation.text, color = muted)
                    if (explanation.seeds.isNotEmpty()) Key("Tune artists") { tune = explanation.seeds }
                }
            }
        }
        when {
            loading || writing -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            current == null -> item {
                Text("Couldn’t check your Discover answers on this server.")
                Key("Retry") { revision++ }
            }
            current.previous.isNotEmpty() -> items(current.previous) { answer ->
                Text(answer.title + " · " + (answer.label ?: "Managed in DroppedNeedle"))
                if (answer.label != null) Key("Undo") {
                    decision = Decision("Undo", "Remove this answer from your DroppedNeedle account?\n\n" + answer.title) {
                        account.undoAnswer(answer)
                    }
                }
            }
            current.actions.isEmpty() -> item { Text("This server needs an artist ID to hide an album.") }
            else -> {
                item { Text("These choices affect Discover on your DroppedNeedle account.", color = muted) }
                items(current.actions) { action ->
                    Key(action.label) {
                        val target = if (action == PickAction.Artist) pick.artist else pick.title + " · " + pick.artist
                        decision = Decision(action.label, target + "\n\nSave this answer to your DroppedNeedle account?") {
                            account.answerRecommendation(current, action)
                        }
                    }
                }
            }
        }
    }
}
