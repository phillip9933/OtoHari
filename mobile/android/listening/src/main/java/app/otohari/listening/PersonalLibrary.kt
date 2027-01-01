package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AlbumMembership(session: DroppedNeedle.Session, access: LibraryAccess, pin: Pin, place: AlbumPlace?,
                             expired: () -> Unit, changed: () -> Unit, inMenu: Boolean = false, mine: Int? = null) {
    val scope = rememberCoroutineScope()
    var busy by remember(pin.id, place) { mutableStateOf(false) }
    var confirm by remember(session, pin.id, access, place, mine) { mutableStateOf<AlbumPlace?>(null) }
    var problem by remember(pin.id, place) { mutableStateOf(false) }
    var undo by remember(session, pin.id, access) { mutableStateOf<AlbumUndo?>(null) }
    if (place == null || problem) {
        Key("Check library status again") { problem = false; changed() }
        return
    }
    val current = place
    val label = when (current) {
        AlbumPlace.Yours -> "Remove from my library"
        AlbumPlace.Server -> if (access.restricted) "Ask to add" else "Add to my library"
        AlbumPlace.Waiting -> "Cancel ask"
        AlbumPlace.Missing -> return
    }
    fun applyChange() {
        if (busy) return
        val completingPart = if (confirm == AlbumPlace.Server && current == AlbumPlace.Yours) mine ?: return else null
        confirm = null
        busy = true
        scope.launch {
            try {
                undo = session.updateAlbum(pin.id, current, access, completingPart).second
                if (undo == null) changed()
            }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { problem = true }
            finally { busy = false }
        }
    }
    undo?.let { receipt ->
        AlertDialog(onDismissRequest = changed, title = { Text("Removed from your library") },
            text = { Text(pin.title) }, confirmButton = {
                TextButton(onClick = {
                    undo = null
                    busy = true
                    scope.launch {
                        try { session.restoreAlbums(receipt); changed() }
                        catch (e: CancellationException) { throw e }
                        catch (_: SessionExpired) { expired() }
                        catch (_: Exception) { problem = true }
                        finally { busy = false }
                    }
                }) { Text("Undo") }
            }, dismissButton = { TextButton(onClick = changed) { Text("Done") } })
        return
    }
    if (inMenu) HorizontalDivider()
    if (current != AlbumPlace.Yours) Text(current.label, color = muted)
    if (current != AlbumPlace.Yours && access.restricted) Text("Approval is required to play this album.", color = muted)
    if (busy) Text("Updating library…", color = muted)
    else MenuAction(!inMenu, if (current == AlbumPlace.Server) R.drawable.oh_plus else R.drawable.oh_minus, label) {
        if (current == AlbumPlace.Waiting) applyChange() else confirm = current
    }
    if (current == AlbumPlace.Yours && mine != null && !busy) {
        val addWhole = if (access.restricted) "Ask to add whole album" else "Add whole album"
        MenuAction(!inMenu, R.drawable.oh_plus, addWhole) { confirm = AlbumPlace.Server }
        if (confirm == AlbumPlace.Server) AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("$addWhole?") },
            text = { Text("DroppedNeedle will include all songs and may request missing tracks using your request quota.") },
            confirmButton = { TextButton(onClick = ::applyChange) { Text(addWhole) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
    if (confirm == current) AlertDialog(onDismissRequest = { confirm = null }, title = { Text(if (current == AlbumPlace.Yours) "Remove ${pin.title}?" else "$label?") },
        text = { Text(if (current == AlbumPlace.Server)
            "If this album is incomplete, DroppedNeedle may request missing tracks and use your request quota."
            else "Server files and downloads stay in place." + if (access.restricted) " Adding it again will need approval." else "") },
        confirmButton = { TextButton(onClick = ::applyChange) { Text(label) } },
        dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
}

@Composable
internal fun SongMembership(session: DroppedNeedle.Session, track: Track, expired: () -> Unit, changed: () -> Unit) {
    if (session.offlineOnly || track.id.isBlank()) return
    val access = session.libraryAccess ?: return
    var place by remember(session, access, track.id) { mutableStateOf<AlbumPlace?>(null) }
    var confirm by remember(track.id) { mutableStateOf(false) }
    var busy by remember(track.id) { mutableStateOf(false) }
    var problem by remember(track.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(session, access, track.id) {
        try { if (session.supportsDN36()) place = session.trackPlace(track.id) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { /* Unavailable for non-library sources. */ }
    }
    val before = place ?: return
    val label = when (before) {
        AlbumPlace.Server -> if (access.restricted) "Ask to add song" else "Add song to my library"
        AlbumPlace.Yours -> "Remove song from my library"
        AlbumPlace.Waiting -> "Cancel song request"
        AlbumPlace.Missing -> return
    }
    if (problem) Key("Check library status again", click = changed)
    else if (busy) Text("Updating library…", color = muted)
    else MenuAction(false, if (before == AlbumPlace.Server) R.drawable.oh_plus else R.drawable.oh_minus, label) { confirm = true }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("$label?") },
        text = { Text(track.title + when (before) {
            AlbumPlace.Yours -> " • The album leaves your library if this is its last song." +
                if (access.restricted) " Adding it again will need approval." else ""
            AlbumPlace.Server -> " • Only this song will be added. Nothing downloads."
            else -> ""
        }) },
        confirmButton = { TextButton(onClick = {
            if (!busy) {
                confirm = false
                busy = true
                scope.launch {
                    try { session.changeTrack(track.id, before, access); changed() }
                    catch (e: CancellationException) { throw e }
                    catch (_: SessionExpired) { expired() }
                    catch (_: Exception) { problem = true }
                    finally { busy = false }
                }
            }
        }) { Text(label) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable
internal fun CopyActions(session: DroppedNeedle.Session, track: Track, expired: () -> Unit, changed: () -> Unit) {
    if (session.offlineOnly || session.libraryAccess == null) return
    val scope = rememberCoroutineScope()
    var review by remember(track.id) { mutableStateOf<RecordingCopies?>(null) }
    var notice by remember(track.id) { mutableStateOf("") }
    var busy by remember(track.id) { mutableStateOf(false) }
    fun load(stars: Int? = null) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (stars != null) { session.rateCopies(requireNotNull(review), stars); changed() }
                review = session.recordingCopies(track)
                notice = if (review == null) "No other verified copies." else ""
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: Exception) { review = null; notice = "Couldn’t confirm copies. Check again." }
              finally { busy = false }
        }
    }
    if (notice.isNotEmpty()) Text(notice, color = muted)
    if (busy) Text("Checking copies…", color = muted)
    else if (review == null) MenuAction(false, R.drawable.oh_search, "Find other copies") { load() }
    else review?.let { group ->
        for (song in group.songs) Text("${song.album} · ${song.format.orEmpty()} · ${group.ratings[song.id]} ★", color = lettering)
        if (group.sharing) Text("One rating for every copy is enabled.", color = muted)
        else {
            var menu by remember { mutableStateOf(false) }
            Box {
                Key("Rate all ${group.songs.size} copies") { menu = true }
                ListeningMenu(menu, onDismissRequest = { menu = false }) {
                    for (stars in 5 downTo 0) DropdownMenuItem(text = { Text(if (stars == 0) "Clear all ratings" else "$stars ★") },
                        onClick = { menu = false; load(stars) })
                }
            }
        }
    }
}

@Composable
internal fun RatingSharing(session: DroppedNeedle.Session, expired: () -> Unit) {
    if (session.libraryAccess == null || session.offlineOnly) return
    val scope = rememberCoroutineScope()
    var pending by remember(session) { mutableStateOf<SharingReview?>(null) }
    var busy by remember(session) { mutableStateOf(false) }
    var message by remember(session) { mutableStateOf("") }
    fun checkSharing(before: SharingReview?) {
        if (busy) return
        busy = true
        pending = null
        scope.launch {
            try {
                if (before == null) pending = session.reviewSharing()
                else message = if (session.changeSharing(before)) "Ratings now stay in sync." else "Each copy keeps its rating."
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: Exception) { message = "Couldn’t confirm this setting. Check it again." }
              finally { busy = false }
        }
    }
    if (message.isNotEmpty()) Text(message, color = muted)
    SecondaryButton(onClick = { checkSharing(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text("One rating for every copy")
    }
    pending?.let { review ->
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text(if (review.enabled) "Stop sharing ratings?" else "Share ratings across verified copies?") },
            text = { Text(if (review.enabled) "Copies keep their current stars. Future changes apply separately."
                else "Rating or clearing one copy changes every verified copy on your account. Conflicting ratings will be merged for ${review.conflicts} recordings.") },
            confirmButton = { TextButton(onClick = { checkSharing(review) }) { Text(if (review.enabled) "Turn off" else "Turn on") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } })
    }
}
