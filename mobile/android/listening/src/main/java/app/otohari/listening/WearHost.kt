package app.otohari.listening

import android.content.Context
import android.os.Looper
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * Process-local host holding the singleton [WearBridge] wired into [PlaybackService].
 */
object WearHost {
    val bridge: WearBridge = WearBridge()

    fun setTransport(transport: WearTransport) {
        bridge.setTransport(transport)
    }
}

/**
 * Bridges [LibraryPlayer] + [DroppedNeedle.Session] state to a pluggable [WearTransport]
 * using bounded [WearPlaybackSnapshot] payloads and executes incoming [WearCommand]s.
 */
class WearBridge(
    initialTransport: WearTransport = NoOpWearTransport,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Attachment(
        val session: DroppedNeedle.Session,
        val library: LibraryPlayer,
        val scope: CoroutineScope,
    ) {
        var feedbackTrackId: String? = null
        var currentFavorite: Boolean = false
        var currentRating: Int = 0
        var feedbackFetchJob: Job? = null
        var publish: ((Boolean) -> Unit)? = null
        lateinit var browser: WearLibraryHost
    }

    @Volatile
    private var transport: WearTransport = initialTransport
    private var attached: Attachment? = null
    private var playbackJob: Job? = null
    private var feedbackJob: Job? = null
    private var lastSnapshot: WearPlaybackSnapshot = WearPlaybackSnapshot.Empty
    private var lastPublishedJson: String? = null

    val isAttached: Boolean get() = attached != null
    val latestSnapshot: WearPlaybackSnapshot get() = lastSnapshot

    init {
        transport.setCommandListener { json -> dispatchJson(json) }
        transport.setLibraryListener(::browse)
    }

    fun setTransport(newTransport: WearTransport) {
        val previous = transport
        if (previous === newTransport) return
        previous.setCommandListener(null)
        previous.setLibraryListener(null)
        attached?.browser?.clear()
        transport = newTransport
        newTransport.setCommandListener { json -> dispatchJson(json) }
        newTransport.setLibraryListener(::browse)
        if (attached != null) {
            lastPublishedJson?.let(newTransport::publishSnapshot)
        }
    }

    private fun browse(node: String, command: String, reply: (String) -> Unit) {
        val target = attached ?: return reply(WearLibrary.UNAVAILABLE)
        target.browser.onRequest(node, command, reply)
    }

    internal fun attach(
        context: Context,
        session: DroppedNeedle.Session,
        library: LibraryPlayer,
        scope: CoroutineScope,
    ): AutoCloseable {
        attached?.browser?.clear()
        val current = Attachment(session, library, scope)
        current.browser = hostWearLibrary(context.applicationContext, session, library, scope) {
            attached === current && scope.isActive
        }
        attached = current
        lastSnapshot = WearPlaybackSnapshot.Empty
        lastPublishedJson = null

        fun refreshFeedbackIfNeeded(song: Track?) {
            val nextId = song?.id
            if (nextId == current.feedbackTrackId) return
            current.feedbackFetchJob?.cancel()
            current.feedbackTrackId = nextId
            if (song == null) {
                current.currentFavorite = false
                current.currentRating = 0
                return
            }
            val store = library.downloads
            val ledger = if (store != null && store.status.value.ready) store.feedback.value else null
            current.currentFavorite = ledger?.get(song.id, FeedbackField.Favorite)?.value == 1
            current.currentRating = (ledger?.get(song.id, FeedbackField.Rating)?.value ?: 0).coerceIn(0, 5)

            if (!session.offlineOnly && store?.online != false) {
                current.feedbackFetchJob = scope.launch {
                    val remoteFav = try {
                        session.favoriteStatus(song)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    val remoteRating = try {
                        session.rating(song)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    if (attached !== current || current.feedbackTrackId != song.id) return@launch
                    val ledgerNow = if (store != null && store.status.value.ready) store.feedback.value else null
                    val favPending = ledgerNow?.get(song.id, FeedbackField.Favorite)
                        ?.let { it.state != FeedbackState.Confirmed } == true
                    val ratingPending = ledgerNow?.get(song.id, FeedbackField.Rating)
                        ?.let { it.state != FeedbackState.Confirmed } == true
                    var updated = false
                    if (!favPending && remoteFav != null && current.currentFavorite != remoteFav) {
                        current.currentFavorite = remoteFav
                        updated = true
                    }
                    if (!ratingPending && remoteRating != null && current.currentRating != remoteRating.coerceIn(0, 5)) {
                        current.currentRating = remoteRating.coerceIn(0, 5)
                        updated = true
                    }
                    if (updated) current.publish?.invoke(false)
                }
            }
        }

        fun buildQueueSlice(player: Player): List<WearQueueItem> {
            val queue = library.queue
            if (queue.isEmpty()) return emptyList()
            val currentIndex = player.currentMediaItemIndex
            val windowSize = WearPlaybackSnapshot.MAX_QUEUE_ITEMS
            val start = if (queue.size <= windowSize || currentIndex !in queue.indices) {
                0
            } else {
                (currentIndex - 2).coerceIn(0, queue.size - windowSize)
            }
            val endExclusive = minOf(queue.size, start + windowSize)
            return buildList(endExclusive - start) {
                for (i in start until endExclusive) {
                    val track = queue[i]
                    add(
                        WearQueueItem(
                            id = track.id,
                            index = i,
                            title = track.title,
                            artist = track.artist,
                            isCurrent = i == currentIndex,
                        )
                    )
                }
            }
        }

        fun publish(force: Boolean) {
            if (attached !== current) return
            val song = library.current
            refreshFeedbackIfNeeded(song)
            val player = library.player
            val previewActive = library.preview.status.value != null
            val playing = player.playWhenReady &&
                player.playbackState != Player.STATE_ENDED &&
                (player.playerError == null || library.reconnecting.value)
            val durationMs = (
                library.duration.takeIf { it > 0L }
                    ?: song?.durationSeconds?.takeIf { it > 0.0 }?.let { (it * 1000.0).toLong() }
                    ?: 0L
                ).coerceAtLeast(0L)
            val positionMs = if (song == null) 0L else player.currentPosition.coerceAtLeast(0L)
            val index = player.currentMediaItemIndex
            val canPrev = song != null && (
                index > 0 ||
                    player.hasPreviousMediaItem() ||
                    library.seekable ||
                    previewActive
                )
            val canNext = song != null && (
                index < library.queue.lastIndex ||
                    player.repeatMode == Player.REPEAT_MODE_ALL ||
                    library.nextNeedsRequest ||
                    previewActive
                )
            val snapshot = WearPlaybackSnapshot(
                trackId = song?.id.orEmpty(),
                title = song?.title.orEmpty(),
                artist = song?.artist.orEmpty(),
                album = song?.album.orEmpty(),
                isPlaying = playing,
                positionMs = positionMs,
                durationMs = durationMs,
                isFavorite = current.currentFavorite,
                rating = current.currentRating.coerceIn(0, 5),
                guestDj = library.guestDJ.value.key,
                canPrevious = canPrev,
                canNext = canNext,
                queue = buildQueueSlice(player),
                updatedAtMs = clock(),
            )
            if (!force && lastPublishedJson != null && snapshot.sameStateAs(lastSnapshot)) return
            lastSnapshot = snapshot
            val json = WearCodec.encodeSnapshot(snapshot)
            lastPublishedJson = json
            transport.publishSnapshot(json)
        }
        current.publish = ::publish

        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = publish(false)
        }
        library.player.addListener(listener)

        val observation = scope.launch {
            launch {
                merge(
                    library.guestDJ,
                    library.occurrence,
                    library.reconnecting,
                    library.upcoming,
                    library.preferences.offlineOnly,
                    library.preferences.autoplay,
                    library.stationStatus,
                    library.preview.status.map { it != null }.distinctUntilChanged(),
                ).collect { publish(false) }
            }
            library.downloads?.let { store ->
                launch {
                    store.status.map { it.ready }.distinctUntilChanged().collect { ready ->
                        if (ready) {
                            val song = library.current
                            if (song != null && current.feedbackTrackId == song.id) {
                                store.feedback.value[song.id, FeedbackField.Favorite]?.let {
                                    current.currentFavorite = it.value == 1
                                }
                                store.feedback.value[song.id, FeedbackField.Rating]?.let {
                                    current.currentRating = it.value.coerceIn(0, 5)
                                }
                            }
                            publish(false)
                        }
                    }
                }
                launch {
                    store.feedback.collect { ledger ->
                        val song = library.current
                        if (song != null && store.status.value.ready && current.feedbackTrackId == song.id) {
                            ledger[song.id, FeedbackField.Favorite]?.let {
                                current.currentFavorite = it.value == 1
                            }
                            ledger[song.id, FeedbackField.Rating]?.let {
                                current.currentRating = it.value.coerceIn(0, 5)
                            }
                        }
                        publish(false)
                    }
                }
            }
        }
        publish(true)

        return AutoCloseable {
            observation.cancel()
            current.feedbackFetchJob?.cancel()
            current.browser.clear()
            library.player.removeListener(listener)
            if (attached === current) {
                playbackJob?.cancel()
                playbackJob = null
                feedbackJob?.cancel()
                feedbackJob = null
                attached = null
                lastSnapshot = WearPlaybackSnapshot.Empty
                lastPublishedJson = null
                transport.publishSnapshot(WearCodec.encodeSnapshot(WearPlaybackSnapshot.Empty))
            }
        }
    }

    fun dispatchJson(raw: String): Boolean {
        val command = WearCodec.decodeCommand(raw) ?: return false
        return dispatch(command)
    }

    fun dispatch(command: WearCommand): Boolean {
        val current = attached ?: return false
        if (Looper.myLooper() == Looper.getMainLooper()) {
            execute(current, command)
        } else {
            current.scope.launch(Dispatchers.Main.immediate) {
                if (attached === current) execute(current, command)
            }
        }
        return true
    }

    private fun execute(target: Attachment, command: WearCommand) {
        val library = target.library
        val session = target.session
        val offline = session.offlineOnly || library.preferences.offlineOnly.value || library.downloads?.online == false
        when (command) {
            WearCommand.PlayPause -> library.toggle()
            WearCommand.Next -> library.next()
            WearCommand.Previous -> library.previous()
            WearCommand.ToggleFavorite -> {
                val track = library.current ?: return
                val store = library.downloads
                feedbackJob?.cancel()
                feedbackJob = target.scope.launch {
                    runCatching {
                        if (store != null && store.status.value.ready && store.keepsFeedback(track.id)) {
                            val currentFav = store.feedback.value[track.id, FeedbackField.Favorite]?.value == 1
                            store.edit(track.id, FeedbackField.Favorite, if (currentFav) 0 else 1)
                        } else if (!session.offlineOnly && store?.online != false) {
                            val currentFav = runCatching { session.favoriteStatus(track) }.getOrNull()
                                ?: target.currentFavorite
                            val updated = session.favorite(track, !currentFav)
                            if (attached === target && target.feedbackTrackId == track.id) {
                                target.currentFavorite = updated
                                target.publish?.invoke(false)
                            }
                        }
                    }
                }
            }
            is WearCommand.SetRating -> {
                val track = library.current ?: return
                val clamped = command.stars.coerceIn(0, 5)
                val store = library.downloads
                feedbackJob?.cancel()
                feedbackJob = target.scope.launch {
                    runCatching {
                        if (store != null && store.status.value.ready && store.keepsFeedback(track.id)) {
                            store.edit(track.id, FeedbackField.Rating, clamped)
                        } else if (!session.offlineOnly && store?.online != false) {
                            val updated = session.rate(track, clamped).coerceIn(0, 5)
                            if (attached === target && target.feedbackTrackId == track.id) {
                                target.currentRating = updated
                                target.publish?.invoke(false)
                            }
                        }
                    }
                }
            }
            WearCommand.StartRadio -> {
                val track = library.current ?: return
                if (offline) {
                    if (library.downloads != null) library.setGuestDJ(GuestDJMode.OfflineLocal)
                    return
                }
                val pin = track.pin().libraryRadio ?: return
                playbackJob?.cancel()
                playbackJob = target.scope.launch {
                    val planned = try {
                        session.openRadio(pin)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        if (target.scope.isActive && library.downloads != null) {
                            library.setGuestDJ(GuestDJMode.OfflineLocal)
                        }
                        return@launch
                    }
                    if (target.scope.isActive && planned.isNotEmpty()) {
                        val combined = listOf(track) + planned.filterNot { it.id == track.id }
                        library.startStation(Station(pin), combined, 0)
                    }
                }
            }
            is WearCommand.SetGuestDj -> {
                val requested = GuestDJMode.restore(command.modeKey)
                val effective = if (offline && requested.requiresNetwork) {
                    GuestDJMode.OfflineLocal
                } else {
                    requested
                }
                library.setGuestDJ(effective)
            }
            is WearCommand.JumpToQueueIndex -> {
                if (command.index in library.queue.indices) {
                    library.jump(command.index)
                }
            }
            WearCommand.RequestSync -> target.publish?.invoke(true)
        }
    }
}
