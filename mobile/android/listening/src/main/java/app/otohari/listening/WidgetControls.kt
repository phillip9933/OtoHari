package app.otohari.listening

import androidx.media3.common.Player
import app.otohari.playback.LibraryPlayer
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** Phone process only. No playback state or listener identifiers go to persistent storage. */
interface WidgetHost {
    val controls: WidgetControls
}

class WidgetControls(private val render: (Display?) -> Unit) {
    enum class Command { Previous, Toggle, Next }

    class Display(val title: String, val artist: String, val playing: Boolean, val canNext: Boolean) {
        private val token = UUID.randomUUID()
        fun action(command: Command) = "otohari.widget.$token." + command.name
    }

    private var display: Display? = null
    internal data class Entry(val queue: Long, val occurrence: Long, val index: Int)
    private var entry: Entry? = null
    private var recheck: (() -> Unit)? = null
    private var perform: ((Command) -> Unit)? = null

    internal fun attach(validate: (() -> Unit)? = null, command: (Command) -> Unit) {
        recheck = validate
        entry = null
        perform = command
        display = null
        refresh()
    }

    internal fun detach() {
        entry = null
        recheck = null
        perform = null
        display = null
        refresh()
    }

    internal fun show(title: String?, artist: String, playing: Boolean, canNext: Boolean = true, item: Entry? = null) {
        if (perform == null) return
        val old = display
        val label = title?.take(256)
        val by = artist.take(256)
        if (label == null && old == null) return
        if (old != null && item == entry && old.title == label && old.artist == by &&
            old.playing == playing && old.canNext == canNext) return
        // A broadcast may arrive after Pause, a skip, or replacement at the very same index.
        // Only the random capability goes to the launcher, never queue or account identifiers.
        entry = item
        display = label?.let { Display(it, by, playing, canNext) }
        refresh()
    }

    fun refresh() = render(display)

    fun receive(action: String?) {
        recheck?.invoke()
        val current = display
        val command = Command.entries.firstOrNull { current != null && current.action(it) == action }
        if (command == null || (command == Command.Next && current?.canNext != true)) refresh()
        else perform?.invoke(command)
    }
}

/** Keep queue-only launcher controls in sync even when a preference or a preview
 * changes without emitting a new Media3 timeline. All callbacks run on Main. */
internal fun WidgetControls.followQueue(library: LibraryPlayer, scope: CoroutineScope): AutoCloseable {
    val player = library.player
    fun update() {
        val song = library.current
        if (song == null || library.preview.status.value != null) {
            show(null, "", false)
            return
        }
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED &&
            (player.playerError == null || library.reconnecting.value)
        val index = player.currentMediaItemIndex
        val next = index < library.queue.lastIndex || player.repeatMode == Player.REPEAT_MODE_ALL ||
            library.nextNeedsRequest
        show(song.title, song.artist, playing, next, WidgetControls.Entry(library.queueID, library.occurrence.value, index))
    }
    val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = update()
    }
    attach(::update) { command ->
        when (command) {
            WidgetControls.Command.Previous -> library.previous()
            WidgetControls.Command.Next -> library.next()
            WidgetControls.Command.Toggle -> library.toggle()
        }
    }
    player.addListener(listener)
    update()
    val observation = scope.launch {
        merge(library.preferences.autoplay, library.preferences.offlineOnly, library.hasMoreSongs,
            library.reconnecting, library.occurrence, library.stationStatus, library.listeningAlong,
            library.preview.status.map { it != null }.distinctUntilChanged()).collect { update() }
    }
    // Disconnect synchronously before the service releases the player or switches accounts.
    return AutoCloseable {
        observation.cancel()
        player.removeListener(listener)
        detach()
    }
}
