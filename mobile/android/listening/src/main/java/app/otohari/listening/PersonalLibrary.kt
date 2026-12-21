package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AlbumMembership(session: DroppedNeedle.Session, access: LibraryAccess, pin: Pin, revision: Int,
                             expired: () -> Unit, changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    var place by remember(pin.id, access, revision) { mutableStateOf<AlbumPlace?>(null) }
    var busy by remember(pin.id) { mutableStateOf(false) }
    var confirm by remember(session, pin.id, access, revision) { mutableStateOf<AlbumPlace?>(null) }
    var problem by remember(pin.id, revision) { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(session, pin.id, access, revision, reload) {
        try { place = session.albumPlace(pin.id); problem = false }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { problem = true }
    }
    if (problem) {
        Key("Check library status again") { reload++ }
        return
    }
    val current = place ?: return
    val label = when (current) {
        AlbumPlace.Yours -> "Remove from my library"
        AlbumPlace.Server -> if (access.restricted) "Ask to add" else "Add to my library"
        AlbumPlace.Waiting -> "Cancel ask"
        AlbumPlace.Missing -> return
    }
    fun applyChange() {
        if (busy) return
        confirm = null
        busy = true
        scope.launch {
            try { place = session.changeAlbum(pin.id, current, access); changed() }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { problem = true }
            finally { busy = false }
        }
    }
    if (current != AlbumPlace.Yours) Text(current.label, color = muted)
    if (current != AlbumPlace.Yours && access.restricted) Text("Approval is required to play this album.", color = muted)
    if (busy) Text("Updating library…", color = muted)
    else Key(label) { if (current == AlbumPlace.Waiting) applyChange() else confirm = current }
    if (confirm == current) AlertDialog(onDismissRequest = { confirm = null }, title = { Text(if (current == AlbumPlace.Yours) "Remove ${pin.title}?" else "$label?") },
        text = { Text(if (current == AlbumPlace.Server)
            "If this album is incomplete, DroppedNeedle may request missing tracks and use your request quota."
            else "Server files and downloads stay in place." + if (access.restricted) " Adding it again will need approval." else "") },
        confirmButton = { TextButton(onClick = ::applyChange) { Text(label) } },
        dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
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
    else if (review == null) Key("Find other copies") { load() }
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
