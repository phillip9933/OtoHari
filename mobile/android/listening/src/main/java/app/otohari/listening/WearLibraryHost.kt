package app.otohari.listening

import android.content.Context
import android.os.SystemClock
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*

/** Each watch has a short-lived view of its own. Never join it to the playback heartbeat. */
internal class WearLibraryHost(
    private val scope: CoroutineScope,
    private val online: () -> Boolean,
    private val load: suspend () -> Pair<List<Pin>, List<Pin>>,
    private val play: suspend (Pin) -> Boolean,
) : WearLibraryListener {
    private class Viewer {
        val library = WearLibrary(SystemClock::elapsedRealtime)
        var request: Job? = null
        var expiry: Job? = null

        fun clear() {
            request?.cancel()
            expiry?.cancel()
            library.clear()
        }
    }

    // Main-thread callbacks from MessageClient and WearBridge. Bound retained
    // pins even if a connected device repeatedly changes its node identifier.
    private val viewers = linkedMapOf<String, Viewer>()

    fun clear() {
        viewers.values.forEach { it.clear() }
        viewers.clear()
    }

    override fun onRequest(node: String, command: String, reply: (String) -> Unit) {
        if (!online()) {
            clear()
            return reply(WearLibrary.OFFLINE)
        }
        val viewer: Viewer
        val selected: Pin?
        if (command == WearLibrary.OPEN) {
            viewers.remove(node)?.clear()
            if (viewers.size >= 4) viewers.remove(viewers.keys.first())?.clear()
            viewer = Viewer()
            viewers[node] = viewer
            selected = null
        } else {
            viewer = viewers[node] ?: return reply(WearLibrary.STALE)
            selected = viewer.library.resolve(this, command) ?: return reply(WearLibrary.STALE)
            viewer.expiry?.cancel()
        }
        viewer.request = scope.launch(Dispatchers.Main.immediate) {
            val response = try {
                withTimeoutOrNull(10_000L) {
                    if (selected != null) {
                        if (play(selected)) WearLibrary.PLAYING else WearLibrary.UNAVAILABLE
                    } else {
                        val (pins, recent) = load()
                        ensureActive()
                        viewer.library.snapshot(this@WearLibraryHost, pins, recent)
                    }
                } ?: WearLibrary.UNAVAILABLE
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                WearLibrary.UNAVAILABLE
            }
            ensureActive()
            if (viewers[node] !== viewer) return@launch
            if (selected != null || !online() || response == WearLibrary.UNAVAILABLE) {
                viewers.remove(node)
                viewer.library.clear()
            } else {
                viewer.expiry = scope.launch(Dispatchers.Main.immediate) {
                    delay(WearLibrary.LIFETIME_MS)
                    if (viewers[node] === viewer) viewers.remove(node)
                    viewer.library.clear()
                }
            }
            reply(if (online()) response else WearLibrary.OFFLINE)
        }
    }
}

internal fun hostWearLibrary(
    context: Context,
    session: DroppedNeedle.Session,
    player: LibraryPlayer,
    scope: CoroutineScope,
    active: () -> Boolean,
): WearLibraryHost {
    fun online() = active() && !session.offlineOnly && !player.preferences.offlineOnly.value &&
        player.downloads?.online != false

    return WearLibraryHost(scope, ::online, load = {
        // Resolve the active account before reading any private Home shortcuts.
        val home = context.getSharedPreferences("home", Context.MODE_PRIVATE)
        val key = home.getString("profile." + session.offlineScope, null)
            ?.takeIf(session::hasVerifiedHomeKey) ?: session.homeKey()
        val encoded = home.getString(key, null)
        val pins = runCatching { Pins.decode(encoded ?: "[]") }.getOrDefault(emptyList())
        val board = if (online()) withTimeoutOrNull(4_000L) {
            session.homeBoard(listOf(HomeShelf.Played))
        } else null
        if (pins.isEmpty() && (board == null || HomeShelf.Played in board.unavailable)) {
            throw java.io.IOException()
        }
        val recent = board?.picks.orEmpty().map { it.pin } +
            board?.albumHistory?.listens.orEmpty().mapNotNull { listen ->
                listen.albumID?.let { Pin(Kind.Album, it, listen.title) }
            }
        pins to recent
    }, play = { pin ->
        // Open the exact selected collection through the phone's existing
        // resolver. A newer phone action wins over a slow playback response.
        val request = player.requestPlay()
        try {
            val page = session.open(pin)
            currentCoroutineContext().ensureActive()
            if (!online() || page.tracks.isEmpty() || !player.acceptPlay(request)) false
            else {
                val next = page.next?.let { Continuation(it, false, false, pin, extent = page.extent) }
                player.play(page.tracks, 0, next)
                true
            }
        } finally {
            player.acceptPlay(request)
        }
    })
}
