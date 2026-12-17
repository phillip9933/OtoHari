package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.SavedMusic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun EditStatus(store: SavedMusic, id: String? = null) {
    val status by store.feedbackStatus.collectAsState()
    val ledger by store.feedback.collectAsState()
    val edits = ledger.outstanding.filter { id == null || it.id == id }
    if (status.unreadable) Text("Saved ratings and favorites couldn’t be read.", color = muted)
    if (edits.isEmpty()) return
    val blocked = edits.count { it.state == FeedbackState.Blocked }
    val waiting = edits.size - blocked
    if (status.syncing) Text("Syncing song changes…", color = muted)
    else {
        if (status.offline) Text("Connect to retry sync.", color = muted)
        else if (status.unauthorized) Text("Sign-in expired. Song changes haven’t synced.", color = muted)
        else if (waiting > 0) Text("Waiting to sync · $waiting", color = muted)
        if (blocked > 0) Text("Song changes declined by DroppedNeedle · $blocked", color = muted)
        Key("Retry sync") { store.syncFeedback(manual = true, only = id) }
    }
}

@Composable
internal fun Feedback(session: DroppedNeedle.Session, track: Track, store: SavedMusic?, changed: () -> Unit, compact: Boolean = false) {
    if (!compact) Heading("Your DroppedNeedle account")
    val offline = store?.status?.collectAsState()?.value
    if (offline?.ready == false) { Text("Loading…", color = muted); return }
    val ledger = store?.feedback?.collectAsState()?.value
    val saved = store?.takeIf { it.keepsFeedback(track.id) }
    if (saved != null && saved.feedbackStatus.collectAsState().value.unreadable) {
        EditStatus(saved, track.id)
        return
    }
    val id = track.id
    val favorite = FeedbackField.Favorite
    val rating = FeedbackField.Rating
    var stars by remember(id) { mutableStateOf<Int?>(null) }
    var liked by remember(id) { mutableStateOf<Boolean?>(null) }
    var busy by remember(id) { mutableStateOf(false) }
    var error by remember(id) { mutableStateOf(false) }
    var checking by remember(id) { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    var favoriteCheck by remember(id) { mutableIntStateOf(0) }
    LaunchedEffect(id, saved, favoriteCheck) {
        checking = true
        val before = ledger?.get(id, favorite)
        try {
            if (saved?.online != false) session.favoriteStatus(track)?.let {
                if (saved != null) saved.observe(id, favorite, if (it) 1 else 0, before)
                else liked = it
            }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { /* Keep any saved choice. */ }
        finally { checking = false }
    }
    LaunchedEffect(id, saved) {
        val before = ledger?.get(id, rating)
        try {
            if (saved?.online != false) {
                val value = session.rating(track)
                if (saved != null) saved.observe(id, rating, value, before)
                else stars = value
            }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { /* Older servers can still support favorites. */ }
    }

    fun save(field: FeedbackField, value: Int) {
        if (busy) return
        busy = true
        error = false
        scope.launch {
            try {
                if (saved != null) saved.edit(id, field, value)
                else {
                    when (field) {
                        FeedbackField.Favorite -> liked = session.favorite(track, value == 1)
                        FeedbackField.Rating -> stars = session.rate(track, value)
                    }
                    changed()
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }

    val selected = if (saved != null) ledger?.get(id, favorite)?.let { it.value == 1 } else liked
    val value = if (saved != null) ledger?.get(id, rating)?.value else stars
    if (compact) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (selected != null) IconButton({ save(favorite, if (selected) 0 else 1) }, enabled = !busy) {
                Icon(painterResource(if (selected) R.drawable.oh_heart_filled else R.drawable.oh_heart),
                    if (selected) "Remove favorite" else "Add to favorites", Modifier.size(20.dp),
                    tint = if (selected) lime else lettering)
            } else if (checking) {
                Box(Modifier.size(48.dp).semantics { contentDescription = "Checking favorite" }, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            } else {
                var menu by remember(id) { mutableStateOf(false) }
                Box {
                    IconButton({ menu = true }, enabled = !busy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(R.drawable.oh_heart), "Favorite options", Modifier.size(20.dp), tint = muted)
                            Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(14.dp), tint = muted)
                        }
                    }
                    ListeningMenu(menu, { menu = false }) {
                        Text("Favorite status unknown", Modifier.padding(16.dp), color = muted)
                        DropdownMenuItem(text = { Text("Add to favorites") },
                            leadingIcon = { Icon(painterResource(R.drawable.oh_heart_filled), null) },
                            onClick = { menu = false; save(favorite, 1) })
                        DropdownMenuItem(text = { Text("Remove favorite") },
                            leadingIcon = { Icon(painterResource(R.drawable.oh_heart), null) },
                            onClick = { menu = false; save(favorite, 0) })
                        if (saved?.online != false && !session.offlineOnly)
                            DropdownMenuItem(text = { Text("Check again") },
                                leadingIcon = { Icon(painterResource(R.drawable.oh_refresh_cw), null) },
                                onClick = { menu = false; favoriteCheck++ })
                    }
                }
            }
            if (value != null || saved != null) Row(Modifier.widthIn(max = 220.dp)) {
                for (i in 1..5) IconButton({ save(rating, if (i == value) 0 else i) },
                    Modifier.weight(1f).height(48.dp).semantics {
                        stateDescription = when (value) { null -> "Rating unknown"; 0 -> "Unrated"; else -> "$value of 5" }
                    }, enabled = !busy) {
                    val filled = i <= (value ?: 0)
                    Icon(painterResource(if (filled) R.drawable.oh_star_filled else R.drawable.oh_star),
                        if (i == value) "Clear rating" else if (i == 1) "Rate 1 star" else "Rate $i stars",
                        Modifier.size(19.dp), tint = if (filled) lime else muted)
                }
            }
        }
    } else when {
        selected != null -> Key(if (selected) "♥ Remove favorite" else "♡ Add to favorites", selected) {
            save(favorite, if (selected) 0 else 1)
        }
        checking && saved == null -> Text("Checking favorite…", color = muted)
        else -> {
            Text(if (checking) "Checking favorite…" else "Favorite status unavailable", color = muted)
            Key("Add to favorites") { save(favorite, 1) }
            Key("Remove favorite") { save(favorite, 0) }
        }
    }
    if (!compact && (value != null || saved != null)) {
        Text(when (value) { null -> "Rating unknown"; 0 -> "Unrated"; else -> "★".repeat(value) }, color = lime)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            for (i in 1..5) androidx.compose.material3.TextButton(
                onClick = { save(rating, if (i == value) 0 else i) },
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = if (i == value) "Clear rating" else if (i == 1) "Rate 1 star" else "Rate $i stars"
                }, contentPadding = PaddingValues(0.dp)
            ) { Text("$i ★") }
        }
        if (value != 0) Key("Clear rating") { save(rating, 0) }
    }
    if (saved != null) EditStatus(saved, id)
    if (busy) Text("Saving…", color = muted)
    if (error) Text("Couldn’t save this change. Try again.", color = muted)
}
