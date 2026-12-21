package app.otohari.listening

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal val LocalHandoff = staticCompositionLocalOf<PlayerHandoffLink?> { null }

@Composable
internal fun rememberHandoff(owner: String?, session: DroppedNeedle.Session, player: LibraryPlayer,
                             foreground: Boolean, television: Boolean): PlayerHandoffLink? {
    if (owner.isNullOrBlank()) return null
    val context = LocalContext.current.applicationContext
    val link = remember(owner, session, player) {
        PlayerHandoffLink(context.getSharedPreferences("linked-players", Context.MODE_PRIVATE), owner,
            if (television) "Android TV" else "Android phone", session, player)
    }
    LaunchedEffect(link, foreground, link.enabled, link.revision) {
        if (foreground && link.enabled) {
            player.awaitQueueRestore()
            link.listen()
        }
    }
    return link
}

// One foreground registration per listener. Never persist endpoint IDs, titles,
// commands or transfer payloads. The server may retry a command after a lost reply.
internal class PlayerHandoffLink(
    private val prefs: SharedPreferences, private val owner: String, private val defaultName: String,
    private val session: DroppedNeedle.Session, private val player: LibraryPlayer
) {
    var enabled by mutableStateOf(prefs.getBoolean("$owner.enabled", false))
        private set
    var name by mutableStateOf(prefs.getString("$owner.name", null) ?: defaultName)
        private set
    var peers by mutableStateOf(emptyList<HandoffDevice>())
        private set
    var here by mutableStateOf<HandoffDevice?>(null)
        private set
    var blocked by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf("")
        private set
    var actionError by mutableStateOf("")
        private set
    var unsupported by mutableStateOf(false)
        private set

    private class Registration {
        val id = UUID.randomUUID().toString()
        var verified = false
        var registered = false
        val wake = Channel<Unit>(Channel.CONFLATED)
        var control: Control? = null
        var receipt: HandoffReceipt? = null
        val completed = linkedMapOf<String, HandoffReceipt>()
        var tracks: List<Track>? = null
        var canTransfer = false
    }
    private class Control(val peer: HandoffDevice, val action: HandoffAction, val send: Boolean)
    private var current: Registration? = null

    var revision by mutableIntStateOf(0)
        private set

    fun enable(value: Boolean) {
        if (enabled == value) return
        revision++
        enabled = value
        prefs.edit().putBoolean("$owner.enabled", value).apply()
        actionError = ""
        problem = ""
        unsupported = false
        if (!value) clear()
    }

    fun rename(input: String) {
        val trimmed = input.trim().ifEmpty { defaultName }
        if (!validName(trimmed)) return
        name = trimmed
        prefs.edit().putString("$owner.name", name).apply()
        refresh()
    }

    fun validName(value: String) = value.none { it.isISOControl() } && value.encodeToByteArray().size <= 60

    fun refresh() { current?.wake?.trySend(Unit) }

    fun control(peer: HandoffDevice, action: HandoffAction, send: Boolean = false) {
        val active = current ?: return
        if (!enabled || !player.handoffReady || busy || peer.busy || peer !in peers || here?.busy == true) return
        if (action == HandoffAction.Transfer && (if (send) here?.canTransfer != true else !peer.canTransfer)) return
        actionError = ""
        busy = true
        active.control = Control(peer, action, send)
        active.wake.trySend(Unit)
    }

    private fun clear() {
        current = null
        peers = emptyList()
        here = null
        busy = false
        blocked = false
    }

    private suspend fun checkCurrent(link: Registration) {
        currentCoroutineContext().ensureActive()
        if (link !== current || !enabled || session.offlineOnly) throw CancellationException()
    }

    // The Compose clock can resume on a worker after the network request. All
    // interaction with Media3, including getters, belongs to its application looper.
    suspend fun listen() = withContext(Dispatchers.Main.immediate) { poll() }

    private fun stopPolling(reason: String) {
        clear()
        problem = reason
    }

    private suspend fun poll() {
        if (session.offlineOnly || !enabled) return
        val link = Registration()
        current = link
        unsupported = false
        try {
            while (true) {
                checkCurrent(link)
                val control = link.control
                if (control != null) {
                    link.control = null
                    try {
                        val peer = control.peer.id
                        val transfer = control.action == HandoffAction.Transfer
                        check(player.handoffReady)
                        session.handoffControl(if (transfer && control.send) link.id else peer, control.action,
                            if (!transfer) null else if (control.send) peer else link.id)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        checkCurrent(link)
                        actionError = "Couldn’t confirm the command. Check the other player."
                    } finally { if (current === link) busy = false }
                }
                val wait = try {
                    sync(link)
                } catch (e: CancellationException) { throw e }
                catch (_: SessionExpired) {
                    checkCurrent(link)
                    stopPolling("Sign in again to link this player.")
                    return
                }
                catch (_: Exception) {
                    checkCurrent(link)
                    peers = emptyList()
                    here = null
                    problem = "Couldn’t reach linked players. Retrying when connected."
                    12_000L
                }
                if (unsupported) link.wake.receive()
                else if (wait > 0) withTimeoutOrNull(wait) { link.wake.receive() }
                else yield()
            }
        } finally {
            if (current === link) clear()
            if (link.registered && !session.offlineOnly) withContext(NonCancellable) {
                withTimeoutOrNull(2500) {
                    try { session.handoffSync(link.id, name, false, false, null, disconnect = true) }
                    catch (_: Exception) { /* DN also expires inactive registrations. */ }
                }
            }
        }
    }

    private suspend fun sync(link: Registration): Long {
        if (!link.verified) {
            // A fallback profile read from storage is insufficient to opt into remote control.
            if (session.earlierPlaybackOwner(owner) == null && session.homeKey() != owner) {
                stopPolling("The account changed. Reopen this player.")
                throw CancellationException()
            }
            checkCurrent(link)
            link.verified = true
        }
        val snapshot = player.handoffSnapshot()
        if (link.tracks !== snapshot?.tracks) {
            link.tracks = snapshot?.tracks
            link.canTransfer = snapshot != null && withContext(Dispatchers.Default) {
                HandoffQueue.capture(snapshot, false) != null
            }
        }
        checkCurrent(link)
        blocked = !player.handoffReady
        val title = if (!blocked) player.current?.title else null
        val response = session.handoffSync(link.id, name, !blocked && player.handoffPlaying,
            link.canTransfer && player.handoffReady && player.queue === link.tracks, title, link.receipt)
        checkCurrent(link)
        link.registered = response != null
        unsupported = response == null
        if (response == null) {
            peers = emptyList()
            here = null
            problem = "Player handoff isn’t available on this server for your account."
            return 0
        }
        link.receipt = null
        here = response.devices.firstOrNull { it.id == link.id }
        peers = response.devices.filterNot { it.id == link.id }
        problem = here?.error.orEmpty()
        val command = response.command ?: return 2_000L
        link.completed[command.id]?.let {
            link.receipt = it
            return 2_000L
        }
        val result = execute(link, command)
        // Keep at most one serialized queue for a retry, and small receipts for older commands.
        if (result.queue != null) link.completed.entries.firstOrNull { it.value.queue != null }?.let {
            it.setValue(HandoffReceipt(it.key, error = "This queue was already transferred."))
        }
        if (link.completed.size >= 32) link.completed.remove(link.completed.keys.first())
        link.completed[result.id] = result
        link.receipt = result
        return 0L
    }

    private suspend fun execute(link: Registration, command: HandoffCommand): HandoffReceipt {
        fun reject(reason: String) = HandoffReceipt(command.id, error = reason)
        if (command.invalid) return reject("This queue is invalid or too large.")
        if (!player.handoffReady) return reject("This player is busy.")
        if (player.current == null && command.queue == null) return reject("Choose music first.")
        try {
            when (command.action) {
                HandoffAction.Play -> if (!player.handoffPlaying) player.resume()
                HandoffAction.Pause -> player.player.pause()
                HandoffAction.Next -> player.next()
                HandoffAction.Previous -> player.previous()
                HandoffAction.Transfer -> {
                    val incoming = command.queue
                    if (incoming != null) player.receiveHandoff(incoming)
                    else {
                        val state = player.handoffSnapshot() ?: return reject("Choose a fully loaded queue.")
                        val token = player.occurrence.value
                        val playing = player.handoffPlaying
                        val transfer = withContext(Dispatchers.Default) { HandoffQueue.capture(state, playing) }
                            ?: return reject("Choose a smaller queue of local tracks.")
                        checkCurrent(link)
                        val fresh = player.handoffSnapshot()
                        if (player.occurrence.value != token || player.handoffPlaying != playing ||
                            fresh == null || state.tracks !== fresh.tracks || state.index != fresh.index ||
                            kotlin.math.abs(state.offsetMs - fresh.offsetMs) > 1500) return reject("The queue changed. Try again.")
                        player.player.pause()
                        return HandoffReceipt(command.id, queue = transfer)
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { return reject("Couldn’t complete the player command.") }
        return HandoffReceipt(command.id)
    }
}
