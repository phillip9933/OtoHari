package app.droppedneedle.mobile

import android.app.Activity
import android.content.Context
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.otohari.playback.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

/** Main-thread owner. Only the foreground chooser may search or approve a new route.
 * Once connected the service owns transport, independent of the activity. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PhoneSpeakers(context: Context, local: Player, http: OkHttpClient, media: (MediaItem) -> SpeakerMedia?) :
    SpeakerRoute, Player.Listener {
    private val app = context.applicationContext
    private var occurrence: Any? = null
    private var source: SpeakerSource? = null
    private val routed = RoutedPlayer(app, local) { item ->
        occurrence = item.localConfiguration?.tag
        SpeakerSource(http, media(item)).also { source = it }
    }
    override val streamInfo: StreamInfo? get() =
        if (connected && occurrence != null && occurrence === routed.currentMediaItem?.localConfiguration?.tag)
            source?.report else null
    override val player: Player get() = routed
    override val connected get() = routed.destination().isNotEmpty()
    private var sonosKey: String? = null
    override val sonos get() = connected && routed.destinationKey() == sonosKey
    override val duration get() = routed.remoteDuration()
    override var onAdvance: ((Boolean) -> Unit)? = null
    private val prefs = app.getSharedPreferences("network-speakers", Context.MODE_PRIVATE)
    private val status = MutableStateFlow(SpeakerState(hidden = SpeakerVisibility.read(prefs.getString("hidden", null))))
    override val state = status.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var epoch = 0
    private var search: GoogleCastDiscovery? = null
    private var picker: GoogleCastPicker? = null
    private var directory: SpeakerDirectory? = null
    private val rooms get() = directory?.rooms.orEmpty()
    private var receivers = emptyMap<String, GoogleCastDiscovery.Receiver>()
    private var approval: Pair<DlnaRenderer, DlnaRenderer>? = null

    init {
        routed.addListener(this)
        routed.remoteAdvance = java.util.function.Consumer { next ->
            onAdvance?.invoke(next.localConfiguration?.tag === routed.currentMediaItem?.localConfiguration?.tag)
        }
    }

    override fun onEvents(player: Player, events: Player.Events) = refresh()

    private fun refresh() {
        val adjustable = connected && routed.isCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)
        val old = status.value
        if (!connected && old.destination != null) {
            sonosKey = null
            occurrence = null
            source = null
        }
        status.value = old.copy(destination = routed.destination().takeIf { connected },
            generation = routed.routeGeneration(), volume = if (adjustable) routed.deviceVolume else null,
            muted = adjustable && routed.isDeviceMuted,
            message = if (connected || old.destination != null) routed.routeError().ifBlank { null } else old.message)
    }

    override fun scan(activity: Activity) {
        if (connected || status.value.connecting || !scope.isActive) return
        dismiss()
        val token = epoch
        status.value = status.value.copy(scanning = true, message = null)
        var remaining = 2
        var warning: String? = null
        fun results(error: String?) {
            if (!error.isNullOrBlank()) warning = error
            val choices = rooms.values.map { SpeakerChoice(it.key, it.name, if (it.hasGroups()) "Sonos" else "DLNA") } +
                receivers.values.map { SpeakerChoice(it.key, it.name.take(96), "Google Cast") }
            remaining--
            status.value = status.value.copy(scanning = remaining > 0, choices = choices.sortedBy { it.name },
                message = warning ?: if (remaining == 0 && choices.isEmpty()) "No speakers found on this network." else null)
        }
        scope.launch {
            val found = try {
                withContext(Dispatchers.IO) { SpeakerDirectory(DlnaDiscovery.find(app)) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (token != epoch) return@launch
            directory = found
            results(if (found == null) "Couldn’t search for Sonos or DLNA devices." else null)
        }
        search = GoogleCastDiscovery(activity) { found, error ->
            if (token == epoch) {
                search = null
                receivers = found.associateBy { it.key }
                results(error)
            }
        }
        search?.start()
    }

    override fun select(activity: Activity, key: String) {
        if (connected || status.value.connecting || !scope.isActive || approval != null) return
        if (status.value.hidden.any { it.key == key }) return
        val room = rooms[key]
        val receiver = receivers[key]
        if (room == null && receiver == null) {
            status.value = status.value.copy(message = "That speaker is no longer available. Refresh and try again.")
            return
        }
        val token = ++epoch
        search?.cancel()
        search = null
        status.value = status.value.copy(scanning = false, connecting = true, message = null,
            connectingName = room?.name ?: receiver?.name)
        if (room != null) resolve(room, null)
        else if (receiver != null) {
            picker = GoogleCastPicker(activity, routed) { error ->
                if (token == epoch) {
                    picker = null
                    finish(error)
                }
            }
            picker?.show(receiver.id, receiver.key)
        }
    }

    override fun hidden(choice: SpeakerChoice, hide: Boolean) {
        val current = status.value
        if (connected || current.connecting || !scope.isActive || hide && choice !in current.choices) return
        val updated = current.hidden.filterNot { it.key == choice.key } + listOfNotNull(choice.takeIf { hide })
        if (updated.size > SpeakerVisibility.limit) {
            status.value = current.copy(message = "Show a hidden speaker before hiding another.")
            return
        }
        status.value = current.copy(hidden = updated)
        prefs.edit { putString("hidden", SpeakerVisibility.encode(updated)) }
    }

    override suspend fun roomControls(): SpeakerRooms {
        val token = epoch
        val snapshot = directory ?: withContext(Dispatchers.IO) {
            SpeakerDirectory(DlnaDiscovery.find(app))
        }
        return PhoneRooms(snapshot) { token == epoch && scope.isActive }
    }

    override fun confirm() {
        val (room, approved) = approval ?: return
        approval = null
        status.value = status.value.copy(confirmGroup = null, connecting = true, connectingName = approved.name)
        resolve(room, approved)
    }

    private fun resolve(room: DlnaRenderer, approved: DlnaRenderer?) {
        val token = epoch
        val snapshot = rooms
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val target = SonosRooms.route(snapshot, room)
                    target to SonosRooms.needsConfirmation(room, target, approved)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (token != epoch) return@launch
            if (result == null) {
                finish("Couldn’t verify the Sonos group. Refresh and select the room again.")
                return@launch
            }
            val (target, confirm) = result
            if (confirm) {
                approval = room to target
                status.value = status.value.copy(connecting = false, connectingName = null, confirmGroup = target.name)
            } else {
                sonosKey = target.key.takeIf { target.hasGroups() }
                routed.connect(target) { if (token == epoch) finish(it) }
            }
        }
    }

    private fun finish(error: String) {
        refresh()
        status.value = status.value.copy(connecting = false, connectingName = null,
            message = error.ifBlank { routed.routeError().takeIf { connected && it.isNotBlank() } })
    }

    override fun pauseAtEnd(enabled: Boolean) = routed.pauseRemoteAtEnd(enabled)

    override fun dismiss() {
        if (!scope.isActive) return
        epoch++
        search?.cancel()
        search = null
        picker?.cancel()
        picker = null
        if (status.value.connecting) routed.disconnect(true, "")
        directory = null
        receivers = emptyMap()
        approval = null
        status.value = status.value.copy(choices = emptyList(), scanning = false, connecting = false,
            confirmGroup = null, connectingName = null, message = null)
        scope.coroutineContext.cancelChildren()
        refresh()
    }

    override fun disconnect() {
        dismiss()
        if (connected) routed.disconnect(true, "")
        refresh()
    }

    override fun close() {
        dismiss()
        scope.cancel()
        routed.removeListener(this)
        routed.remoteAdvance = null
        onAdvance = null
        // LibraryPlayer releases the routed player, including its relay and local engine.
    }
}
