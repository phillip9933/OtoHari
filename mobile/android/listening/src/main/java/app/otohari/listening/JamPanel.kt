package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*

internal data class JamReview(val title: String, val detail: String, val action: JamAction, val queueID: Long? = null)

@Composable
internal fun JamButton(session: DroppedNeedle.Session, library: LibraryPlayer, expired: () -> Unit, song: Track? = null, phoneMenu: Boolean = false) {
    var open by remember(session) { mutableStateOf(false) }
    if (song == null) TextButton(onClick = { open = true }) { Text("Jams") }
    else MenuAction(!phoneMenu, R.drawable.oh_users_round, "Add to Jam") { open = true }
    if (open) JamPanel(session, library, expired, song) { open = false }
}

@Composable
internal fun JamPanel(session: DroppedNeedle.Session, library: LibraryPlayer, expired: () -> Unit, song: Track?,
                      layout: HomeLayout? = null, close: () -> Unit) {
    val live by library.listeningAlong.collectAsState()
    val held by library.jamPaused.collectAsState()
    var page by remember { mutableStateOf<JamPage?>(null) }
    var review by remember { mutableStateOf<JamReview?>(null) }
    var picker by remember(page?.jam?.id) { mutableStateOf<JamSource?>(null) }
    var pickerQuery by remember(picker) { mutableStateOf("") }
    var directory by remember(page?.jam?.id) { mutableStateOf<List<JamListener>?>(null) }
    var listenerSearch by remember(directory != null) { mutableStateOf("") }
    var guests by remember(page?.jam?.id) { mutableStateOf(false) }
    var tab by remember(page?.jam?.id) { mutableStateOf(JamTab.Queue) }
    val phone = !LocalTelevision.current
    val language = LocalLanguage.current.active
    var roster by remember(page?.jam?.id) { mutableStateOf(false) }
    var selectedSong by remember(page?.jam?.id) { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var transfer by remember { mutableStateOf<JamPage?>(null) }
    fun host(here: JamPage) {
        transfer = null
        if (!library.listenAlong(here, hosting = true))
            message = "Use local playback at normal speed and try again."
    }
    transfer?.let { selected ->
        AlertDialog(onDismissRequest = { transfer = null }, title = { Text("Move playback here?") },
            text = { Text("This device will control the Jam. If another music app keeps playing, pause it there.") },
            confirmButton = { Key("Move playback here") { host(selected) } },
            dismissButton = { Key("Cancel") { transfer = null } })
        return
    }
    val scope = rememberCoroutineScope()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    fun load(action: JamAction? = null, people: Boolean = false) {
        if (busy) return
        busy = true
        message = ""
        val before = page
        picker = null
        review = null
        scope.launch {
            try {
                if (people) {
                    directory = session.jamListeners(checkNotNull(before))
                } else {
                    directory = null
                    val result = if (action == null) session.jams() else session.changeJam(checkNotNull(before), action)
                    ensureActive()
                    if (action == JamAction.Leave) library.stopListeningAlong()
                    page = result
                    if (result == null) message = "Jams need DroppedNeedle 3.5 or later."
                }
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) {
                if (people) {
                    message = "Couldn’t load the listener directory. Try again."
                    return@launch
                }
                page = null
                directory = null
                message = if (action == null) "Couldn’t load Jams. Try refreshing."
                    else "Couldn’t confirm this change. Refresh to check the Jam."
            } finally { busy = false }
        }
    }
    fun confirmStart(pending: JamReview) {
        val snapshot = (pending.action as JamAction.Start).queue
        if (pending.queueID == null) return load(pending.action)
        // A little playback progress is fine. Never substitute a new song or a reordered queue.
        val now = library.accountSnapshot()
        if (pending.queueID != library.queueID || now == null || now.index != snapshot.index ||
            now.tracks.map { it.id } != snapshot.tracks.map { it.id }) {
            review = null
            message = "The queue changed. Choose it again to review."
            return
        }
        load(JamAction.Start(now))
    }
    LaunchedEffect(live) {
        if (live != null && !busy && review == null) page = live
    }
    LaunchedEffect(session) { load() }
    // A host has five seconds to answer. Live playback already follows Jam events.
    val awaitingHost = (page?.jam?.steeringWaitMs ?: 0) > 0
    LaunchedEffect(session, awaitingHost) {
        while (isActive) {
            delay(if (awaitingHost) 1000L else 15000L)
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                live == null && !busy && review == null && picker == null && directory == null && page != null) load()
        }
    }
    fun back() {
        if (busy) return
        when {
            review != null -> review = null
            directory != null -> directory = null
            roster -> roster = false
            !phone && selectedSong != null -> selectedSong = null
            else -> close()
        }
    }
    val pending = review
    val listeners = directory
    val current = page
    val jam = current?.jam
    if (guests && current != null && jam?.host == true) {
        JamGuestPanel(session, current, expired) { guests = false; load() }
        return
    }
    if (layout != null && picker != null && jam == null && pending == null) {
        JamSourcePicker(checkNotNull(picker), session, library, layout, pickerQuery, { pickerQuery = it }, expired,
            back = { picker = null }, choose = { review = it })
        return
    }
    val track = song ?: library.current
    val profile = current?.myProfile
    var photo by remember(session, jam?.id, profile?.hasPhoto) { mutableStateOf<android.graphics.Bitmap?>(null) }
    val showPeople = phone && tab == JamTab.People && jam != null
    LaunchedEffect(session, jam?.id, showPeople, profile?.hasPhoto) {
        if (showPeople && profile?.hasPhoto == true && photo == null) {
            try {
                photo = withContext(Dispatchers.Default) {
                    session.profilePhoto(profile)?.let { portraitBitmap(it, square = true) }
                }
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: Exception) { /* A missing photo never blocks participation. */ }
        }
    }
    val detail = listeners != null || roster || selectedSong != null
    LaunchedEffect(jam) {
        if (selectedSong != null && jam?.upcoming?.drop(1)?.none { it.id == selectedSong } != false) selectedSong = null
    }
    val title = pending?.title ?: when {
        listeners != null -> "Invite a listener"
        roster -> "Listeners"
        jam == null && layout != null && current != null -> "Start a Jam"
        else -> jam?.name ?: "Jams"
    }
    val exit = if (pending != null) "Cancel" else if (detail && (!phone || selectedSong == null)) "Back" else "Close"
    val starting = pending?.action is JamAction.Start && (phone || layout != null)
    val activeTab = tab.takeIf { phone && jam != null && pending == null && listeners == null }
    JamSheet(title, exit, ::back, busy,
        refresh = if (pending == null) ({ load(people = listeners != null) }) else null,
        confirm = when {
            starting -> "Start Jam"
            pending == null -> null
            phone && pending.action == JamAction.Leave -> if (jam?.host == true) "End Jam" else "Leave Jam"
            else -> "Confirm"
        }, destructive = pending?.action == JamAction.Leave,
        commit = {
            if (pending != null) {
                if (starting && layout != null) confirmStart(pending) else load(pending.action)
            }
        }, tab = activeTab, change = { tab = it; selectedSong = null }) {
        key(activeTab, pending, listeners != null, roster) {
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (message.isNotEmpty()) item { Text(message) }
                if (pending != null) {
                    item {
                        val source = (pending.action as? JamAction.Start)?.queue
                        val sample = source?.let { it.tracks[it.index] } ?: (pending.action as? JamAction.Add)?.track
                        if (phone && sample != null) {
                            JamTrack(library, sample, current = true)
                            Spacer(Modifier.height(12.dp))
                        }
                        if (!phone || pending.action !is JamAction.Add) Text(pending.detail, color = muted)
                    }
                } else if (listeners != null) {
                    item {
                        if (listeners.isEmpty()) Text("No one else to invite yet", style = MaterialTheme.typography.titleMedium)
                        Text("Only accounts with a saved display name appear here. Listeners can be offline. People already invited or in this Jam are hidden.",
                            color = muted, style = MaterialTheme.typography.bodyMedium)
                        if (listeners.isEmpty()) Text("Ask them to save a display name in Settings → Profile, then refresh.",
                            Modifier.padding(top = 8.dp), color = muted)
                    }
                    if (phone && (listeners.size > 6 || listenerSearch.isNotEmpty())) item {
                        OutlinedTextField(listenerSearch, { listenerSearch = it }, Modifier.fillMaxWidth(),
                            singleLine = true, shape = RoundedCornerShape(12.dp), label = { Text("Search listeners") },
                            leadingIcon = { Icon(painterResource(R.drawable.oh_search), null, Modifier.size(20.dp)) },
                            trailingIcon = if (listenerSearch.isEmpty()) null else ({ PhoneIcon("Clear search", R.drawable.oh_x) { listenerSearch = "" } }))
                    }
                    val matches = listeners.filter { it.name.contains(listenerSearch.trim(), ignoreCase = true) }
                    if (matches.isEmpty() && listeners.isNotEmpty()) item { Text("No matches", color = muted) }
                    items(matches) { person ->
                        MenuAction(!phone, R.drawable.oh_user_round, person.name) { review = JamReview("Invite to Jam?", person.name, JamAction.Invite(person)) }
                    }
                } else if (jam != null && roster) {
                    items(jam.participants, key = { it.id }) { person ->
                        JamParticipantRow(person, jam.host) { review = it }
                    }
                } else if (current != null) {
                    if (jam == null && layout != null) {
                        item {
                            JamSources(library, open = { message = ""; picker = it }, choose = { message = ""; review = it })
                        }
                    } else if (jam == null) {
                        item {
                            if (phone && song != null) JamTrack(library, song, current = true)
                            Text("Share songs with other listeners. Your own queue stays separate.",
                                Modifier.padding(vertical = 10.dp), color = muted)
                            JamPlaybackAction("Start a Jam", R.drawable.oh_users_round) {
                                val source = song?.let { QueueSnapshot(listOf(it), 0, 0, 0, null) } ?: library.accountSnapshot()
                                if (source == null) message = language[library.unavailableJamQueueHint()]
                                else review = JamReview("Start a Jam?", "Share from “" + source.tracks[source.index].title +
                                    "” onward. The Jam starts paused. Choose Play Jam here when ready.", JamAction.Start(source))
                            }
                        }
                    } else {
                        val music = !phone || tab == JamTab.Queue
                        val people = !phone || tab == JamTab.People
                        val settings = !phone || tab == JamTab.Settings
                        if (music) item {
                            Text(when {
                                jam.host && live != null -> if (held) "Jam paused" else "Hosting on this device"
                                jam.playing -> "Playing on the host’s device"
                                jam.host -> "Jam paused"
                                else -> "Host paused"
                            }, color = muted)
                            if (phone) JamTrack(library, jam.upcoming.first().track, jam.upcoming.first().credit, current = true)
                            else JamSongRow(library, jam.upcoming.first()) { Text(jam.upcoming.first().label, color = lime) }
                            if (jam.canSteer && !(jam.host && live != null)) {
                                JamSteeringKeys(jam) { if (!awaitingHost) load(it) }
                            }
                        }
                        if (music && jam.canHostHere) item {
                            if (live == null) {
                                JamPlaybackAction(if (jam.playing) "Move playback here" else "Play Jam here", R.drawable.oh_play_filled) {
                                    if (jam.playing) transfer = current else host(current)
                                }
                                Text("Plays for everyone. Your queue returns paused.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = muted)
                            } else {
                                if (phone) JamHostTransport(library, held) else JamHostKeys(library, held)
                                if (!phone) Key("Stop hosting") { library.stopListeningAlong() }
                            }
                        }
                        if (music && jam.canListenAlong) item {
                            if (live?.jam?.id == jam.id) {
                                JamPlaybackAction(if (held) "Rejoin live" else "Pause here", if (held) R.drawable.oh_play else R.drawable.oh_pause) { library.pauseJam(!held) }
                                if (!phone) Key("Stop listening") { library.stopListeningAlong() }
                            } else {
                                JamPlaybackAction("Listen along", R.drawable.oh_headphones) {
                                    if (!library.listenAlong(current))
                                        message = "Use local playback at normal speed and try again."
                                }
                                Text("Follow the host on this device. Your queue returns paused.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = muted)
                            }
                        }
                        if (music && track != null && (live == null || song != null)) item {
                            MenuAction(!phone, R.drawable.oh_list_plus, if (song == null) "Add current song" else "Add to Jam") { review = JamReview("Add to Jam?", track.title + " · " + track.artist, JamAction.Add(track)) }
                        }
                        if (music && jam.host && track != null && song != null) item {
                            MenuAction(!phone, R.drawable.oh_list_start, "Play next in Jam") {
                                review = JamReview("Play next in Jam?", track.title + " · " + track.artist,
                                    JamAction.Add(track, next = true))
                            }
                        }
                        if (!phone && jam.participants.isNotEmpty()) item {
                            Key("Listeners") { selectedSong = null; roster = true }
                        }
                        if (people && jam.host) {
                            item {
                                if (phone) DirectoryLink("Invite listeners", R.drawable.oh_users_round, category = true,
                                    subtitle = "Choose someone on this server") { load(people = true) }
                                else Key("Invite listeners") { load(people = true) }
                            }
                            item {
                                val openGuest = { selectedSong = null; guests = true }
                                if (phone) DirectoryLink("Guest link", R.drawable.oh_external_link, category = true,
                                    subtitle = "For people without an account", click = openGuest)
                                else Key("Guest link", click = openGuest)
                            }
                        }
                        if (phone && people) {
                            item { JamSection("Listeners") }
                            if (jam.participants.isEmpty()) item { Text("No listeners yet.", color = muted) }
                            items(jam.participants, key = { "person-" + it.id }) { person ->
                                JamParticipantRow(person, jam.host, profile, photo) { review = it }
                            }
                        }
                        if (phone && settings) item {
                            JamSection("This device")
                            Text(when {
                                live == null -> "You’re using your personal queue."
                                jam.host -> "Hosting on this device. Stop hosting to return to your personal queue."
                                else -> "Listening along on this device. Stop listening to return to your personal queue."
                            }, color = muted, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (phone && settings && live != null) item {
                            MenuAction(false, R.drawable.oh_headphones, if (jam.host) "Stop hosting" else "Stop listening") {
                                library.stopListeningAlong()
                            }
                        }
                        if (settings && jam.host) {
                            if (phone) item { JamSection("Host controls") }
                            item { JamPolicy("Review song requests", "Approve new requests before they join the queue.",
                                jam.songsWait, if (jam.songsWait) "Approve requests automatically" else "Review requests first") {
                                review = JamReview(if (jam.songsWait) "Approve requests automatically?" else "Review requests first?", "Applies to new requests only.",
                                    JamAction.RequireApproval(!jam.songsWait))
                            } }
                            item { JamPolicy("Shared controls", "Let members skip, seek and move songs.",
                                jam.membersSteer, if (jam.membersSteer) "Only host controls playback" else "Let members skip and move songs") {
                                review = JamReview(if (jam.membersSteer) "Limit controls to the host?" else "Share controls with members?", "Covers skipping, seeking and moving songs.",
                                    JamAction.AllowSteering(!jam.membersSteer))
                            } }
                        }
                        if (settings) item {
                            if (phone) HorizontalDivider()
                            val label = if (jam.host) "End Jam" else "Leave Jam"
                            TextButton(onClick = {
                                review = JamReview("$label?", if (jam.host) "This ends the Jam for everyone." else jam.name, JamAction.Leave)
                            }, modifier = if (phone) Modifier.fillMaxWidth().heightIn(min = 48.dp) else Modifier) {
                                if (phone) { Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_log_out), null, tint = warning); Spacer(Modifier.width(10.dp)) }
                                Text(label, color = warning)
                            }
                        }
                        if (music) {
                            if (jam.waiting.isNotEmpty()) item { JamSection("Waiting for approval") }
                            if (jam.approvableIDs.size > 1) item {
                                MenuAction(!phone, R.drawable.oh_list_checks, "Approve all") {
                                    review = JamReview("Approve all playable requests?",
                                        "Add " + jam.approvableIDs.size + " songs to the Jam. Unavailable requests stay pending.",
                                        JamAction.ApproveAll(jam.approvableIDs))
                                }
                            }
                            items(jam.waiting, key = { "request-" + it.id }) { song ->
                                RequestRow(!jam.canRemove(song.id)) {
                                    if (phone) JamTrack(library, song.track, song.credit) else JamSongRow(library, song) { Text(song.label) }
                                    if (!jam.host && jam.canRemove(song.id)) Key("Withdraw request") {
                                        review = JamReview("Withdraw request?", song.label, JamAction.Remove(song.id))
                                    }
                                    if (jam.host) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (song.track != null) Key("Approve") { load(JamAction.Approve(song.id)) }
                                        Key("Decline") { review = JamReview("Decline request?", song.label, JamAction.Decline(song.id)) }
                                    }
                                }
                            }
                            if (jam.upcoming.size > 1) item { JamSection("Up next") }
                            else if (phone) item { Text("No more songs in the Jam.", color = muted) }
                            if (jam.upNextIDs.size > 1) item {
                                MenuAction(!phone, R.drawable.oh_list_end, "Clear up next") {
                                    review = JamReview("Clear up next?",
                                        "Remove " + jam.upNextIDs.size + " songs for everyone. The current song and pending requests stay.",
                                        JamAction.ClearUpcoming(jam.upNextIDs))
                                }
                            }
                            items(jam.upcoming.drop(1), key = { "song-" + it.id }) { song ->
                                val moves = jam.moves(song.id)
                                val remove = jam.canRemove(song.id)
                                val selected = selectedSong == song.id
                                RequestRow(!remove && moves.isEmpty()) {
                                    if (phone) JamTrack(library, song.track, song.credit, expanded = selected,
                                        click = if (remove || moves.isNotEmpty()) ({
                                            selectedSong = if (selected) null else song.id
                                        }) else null)
                                    else JamSongRow(library, song) {
                                        if (remove || moves.isNotEmpty()) {
                                            Key(song.label, selected) { selectedSong = if (selected) null else song.id }
                                        } else Text(song.label)
                                    }
                                    if (selected) {
                                        if (jam.host && live?.jam?.id == jam.id && !held && song.track != null) {
                                            MenuAction(!phone, R.drawable.oh_play, "Play now") {
                                                library.playJamSong(jam.id, jam.upcoming.first().id, song.id)
                                                selectedSong = null
                                            }
                                        }
                                        moves.forEach { move ->
                                            MenuAction(!phone, when (move.direction) {
                                                JamDirection.Next -> R.drawable.oh_list_start
                                                JamDirection.Earlier -> R.drawable.oh_arrow_down_up
                                                JamDirection.Later -> R.drawable.oh_arrow_down_up
                                            }, when (move.direction) {
                                                JamDirection.Next -> "Play next"
                                                JamDirection.Earlier -> "Move up"
                                                JamDirection.Later -> "Move down"
                                            }) { load(move) }
                                        }
                                        if (remove) MenuAction(!phone, R.drawable.oh_x, "Remove from Jam") {
                                            review = JamReview("Remove from Jam?", song.label, JamAction.Remove(song.id))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (jam == null || !phone || tab == JamTab.People) {
                        if (current.invites.isNotEmpty()) item { JamSection("Invitations") }
                        items(current.invites) { invite ->
                            Text(invite.name + " · " + invite.host)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (jam == null) Key("Join") { load(JamAction.Answer(invite, true)) }
                                Key("Decline") { load(JamAction.Answer(invite, false)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JamSteeringKeys(jam: Jam, send: (JamAction) -> Unit) {
    if (!LocalTelevision.current) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.CenterHorizontally)) {
            AlbumIcon("Previous", R.drawable.oh_skip_back) { send(JamAction.Skip(false)) }
            if (jam.seekTarget(false) != null) TextButton(onClick = { send(JamAction.Seek(false)) }) { Text("Back 15s") }
            if (jam.seekTarget(true) != null) TextButton(onClick = { send(JamAction.Seek(true)) }) { Text("Forward 15s") }
            AlbumIcon("Next", R.drawable.oh_skip_forward) { send(JamAction.Skip(true)) }
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("Previous") { send(JamAction.Skip(false)) }
            Key("Next") { send(JamAction.Skip(true)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (jam.seekTarget(false) != null) Key("Back 15s") { send(JamAction.Seek(false)) }
            if (jam.seekTarget(true) != null) Key("Forward 15s") { send(JamAction.Seek(true)) }
        }
    }
    jam.steeringWaitMs?.let { wait ->
        Text(if (wait > 0) "Waiting for the host’s player…" else "The host’s player hasn’t answered.", color = muted)
    }
}

@Composable
private fun JamSongRow(library: LibraryPlayer, song: JamSong, label: @Composable () -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        QueueCover(library, song.track, 38)
        Column {
            label()
            song.credit?.let { Text(it, color = muted) }
        }
    }
}

private val JamSong.credit get() = requester?.let { if (it.self) "Added by you" else "Added by " + it.name }

@Composable
private fun JamParticipantRow(person: JamPerson, host: Boolean, profile: AccountProfile? = null,
                              photo: android.graphics.Bitmap? = null, confirm: (JamReview) -> Unit) {
    val role = when {
        person.host -> "Host"
        person.state == "invited" -> "Invited"
        person.canAdmit -> "Waiting at the door"
        person.guest -> "Guest"
        else -> "Listener"
    }
    RequestRow(!host || !person.canDismiss) {
        val name = person.label(profile)
        if (LocalTelevision.current) {
            Text(name)
            Text(role, color = muted)
        } else JamPersonLabel(name, role, if (person.self) photo else null)
        if (person.privateName) {
            Text("Your name is private. Choose a display name in Settings → Profile so others can invite you.",
                color = muted, style = MaterialTheme.typography.bodyMedium)
        }
        if (host && person.canDismiss) {
            if (person.canAdmit) Key("Admit guest") {
                confirm(JamReview("Admit guest?", person.name, JamAction.Manage(person, true)))
            }
            val action = when {
                person.canAdmit -> "Decline guest"
                person.state == "invited" -> "Cancel invitation"
                else -> "Remove listener"
            }
            val detail = when {
                person.state != "joined" -> person.name
                person.guest -> "Removing " + person.name + " drops their waiting songs, changes the guest code and clears everyone waiting at the door."
                else -> "Remove " + person.name + " and their waiting songs? Approved songs stay."
            }
            TextButton(onClick = { confirm(JamReview("$action?", detail, JamAction.Manage(person, false))) }) {
                Text(action, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

private val JamSong.label get() = track?.let { it.title + " · " + it.artist } ?: "Unavailable song"


@Composable
internal fun JamHostKeys(library: LibraryPlayer, held: Boolean) {
    Key(if (held) "Resume Jam" else "Pause Jam") { library.pauseJam(!held) }
    if (!held) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key("Previous") { library.previous() }
        Key("Next") { library.next() }
    }
}
