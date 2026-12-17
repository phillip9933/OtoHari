package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*

internal fun QueueSnapshot.summary(): String {
    val seconds = offsetMs / 1000
    val time = (seconds / 60).toString() + ":" + (seconds % 60).toString().padStart(2, '0')
    val song = tracks[index]
    return song.title + " · " + song.artist + "\n" + (index + 1) + " of " + tracks.size + " · " + time
}

/** Probe only on queue screens. An older server must not interfere with local saves. */
@Composable
internal fun AccountQueueButton(session: DroppedNeedle.Session, library: LibraryPlayer, enabled: Boolean,
                                expired: () -> Unit, loaded: () -> Unit, label: String = "DN queue") {
    var observed by remember(session) { mutableStateOf<AccountQueue?>(null) }
    var open by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<QueueSnapshot?>(null) }
    var confirmLoad by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var stale by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val shared by library.sharedQueue.collectAsState()
    val stopped by library.sharingStopped.collectAsState()
    var auto by remember { mutableStateOf(false) }
    var origin by remember { mutableLongStateOf(0) }
    LaunchedEffect(shared) { shared?.let { observed = it } }

    LaunchedEffect(session) {
        try {
            val current = session.accountQueue()
            ensureActive()
            observed = current ?: library.sharedQueue.value
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { /* The optional account route could not be verified. */ }
    }
    val remote = observed ?: return

    fun run(action: suspend CoroutineScope.() -> Unit) {
        if (busy) return
        busy = true
        message = ""
        confirmLoad = false
        draft = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { ensureActive(); expired() }
              catch (_: AccountQueueChanged) {
                  stale = true
                  message = "The queue changed. Refresh and check it again."
              } catch (_: Exception) {
                  stale = true
                  message = "Couldn’t verify the DN queue. Refresh before trying again."
              } finally { busy = false }
        }
    }
    fun back() {
        if (busy) return
        if (draft != null || confirmLoad) { draft = null; confirmLoad = false }
        else open = false
    }
    TextButton(onClick = { open = true; auto = false }, enabled = enabled) { Text(label) }
    if (!open) return
    val target = draft
    val state = remote.snapshot
    AlertDialog(onDismissRequest = ::back,
        title = { Text(when {
            target != null -> "Replace the DN queue?"
            confirmLoad -> "Replace this device’s queue?"
            else -> "Shared play queue"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (busy) LinearProgressIndicator()
                if (message.isNotEmpty()) Text(message)
                if (target != null || confirmLoad) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Share on pause", Modifier.weight(1f))
                        ListeningSwitch(checked = auto, onCheckedChange = { auto = it },
                            modifier = Modifier.semantics { contentDescription = "Share on pause" })
                    }
                    Text("Save this queue to DN each time you pause, until you change queues or close the app.", color = muted)
                } else if (shared != null) {
                    Key("Stop sharing on pause") { library.shareOnPause(); auto = false }
                } else if (stopped) Text("Sharing stopped. Refresh to check the DN queue.")
                if (target != null) {
                    Text(target.summary())
                    Text("Saves this order and position for your other players. DN may omit unavailable songs. Named queues stay on this device.")
                } else {
                    Text(state?.summary() ?: "No playable songs saved on DN.")
                    if (confirmLoad) Text("Playback will pause. Other players won’t change.")
                    else if (!busy) {
                        Text("Save your place or pick up where another device left off.", color = muted)
                        if (!stale) {
                            if (state != null) Key("Load paused") { auto = shared != null; confirmLoad = true }
                            Key("Save current to DN") {
                                message = ""
                                origin = library.queueID
                                auto = shared != null
                                draft = library.accountSnapshot()
                                if (draft == null) message = "Choose a fully loaded queue of 1–500 songs outside radio."
                            }
                        }
                        Key("Refresh") {
                            run {
                                val next = session.accountQueue()
                                ensureActive()
                                observed = next
                                if (stopped || next == null) library.shareOnPause()
                                stale = false
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                target != null -> Key("Save to DN") {
                    run {
                        if (origin != library.queueID) throw AccountQueueChanged()
                        library.shareOnPause()
                        val result = session.saveAccountQueue(remote, target)
                        ensureActive()
                        if (auto && origin == library.queueID) library.shareOnPause(result)
                        observed = result
                        message = "Saved to DN."
                    }
                }
                confirmLoad -> Key("Load paused") {
                    run {
                        library.resumeAccountQueue(remote)
                        if (auto) library.shareOnPause(remote)
                        open = false
                        loaded()
                    }
                }
                else -> TextButton(onClick = ::back, enabled = !busy) { Text("Close") }
            }
        },
        dismissButton = { if (target != null || confirmLoad) Key("Cancel", click = ::back) })
}
