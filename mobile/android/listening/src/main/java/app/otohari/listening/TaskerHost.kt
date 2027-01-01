package app.otohari.listening

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** Implemented by the phone Application to bridge Tasker intents into PlaybackService. */
interface TaskerHost {
    val taskerBridge: TaskerBridge
    var taskerEnabled: Boolean
}

/**
 * Process-local bridge routing validated Tasker commands to the active [LibraryPlayer]
 * and publishing sanitized playback/track snapshots back to the phone receiver layer.
 */
class TaskerBridge(
    private val isEnabled: () -> Boolean,
    private val emitEvent: (EventKind, PlaybackSnapshot) -> Unit,
) {
    enum class EventKind { TrackChanged, PlaybackStateChanged }
    enum class QueryKind { Artist, Album, Playlist, Track }

    data class PlaybackSnapshot(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val isPlaying: Boolean,
        val durationMs: Long,
        val isFavorite: Boolean = false,
        val rating: Int = 0,
        val guestDj: String = GuestDJMode.Off.key,
    )

    sealed interface Command {
        data object PlayPause : Command
        data object Play : Command
        data object Pause : Command
        data object Next : Command
        data object Previous : Command
        data object Stop : Command
        data class PlayQuery(val query: String, val kind: QueryKind?) : Command
        data object StartRadio : Command
        data class SetMusicEq(val preset: String?) : Command
        data class SetGuestDj(val mode: GuestDJMode) : Command
        data object ToggleFavorite : Command
        data class SetRating(val stars: Int) : Command
        data class SetSleepTimer(val minutes: Int?, val endOfTrack: Boolean) : Command
    }

    private class Attachment(
        val context: Context,
        val session: DroppedNeedle.Session,
        val library: LibraryPlayer,
        val scope: CoroutineScope,
    ) {
        var feedbackTrackId: String? = null
        var currentFavorite: Boolean = false
        var currentRating: Int = 0
        var feedbackFetchJob: Job? = null
        var publish: (() -> Unit)? = null
    }

    private var attached: Attachment? = null
    private var playbackJob: Job? = null
    private var feedbackJob: Job? = null

    val isAttached: Boolean get() = attached != null

    internal fun attach(
        context: Context,
        session: DroppedNeedle.Session,
        library: LibraryPlayer,
        scope: CoroutineScope,
    ): AutoCloseable {
        val current = Attachment(context.applicationContext, session, library, scope)
        attached = current

        var lastTrackId: String? = null
        var lastSnapshot: PlaybackSnapshot? = null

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
                    val remoteFav = try { session.favoriteStatus(song) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { null }
                    val remoteRating = try { session.rating(song) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { null }
                    if (attached !== current || current.feedbackTrackId != song.id) return@launch
                    val ledgerNow = if (store != null && store.status.value.ready) store.feedback.value else null
                    val favPending = ledgerNow?.get(song.id, FeedbackField.Favorite)?.let { it.state != FeedbackState.Confirmed } == true
                    val ratingPending = ledgerNow?.get(song.id, FeedbackField.Rating)?.let { it.state != FeedbackState.Confirmed } == true
                    var updated = false
                    if (!favPending && remoteFav != null && current.currentFavorite != remoteFav) {
                        current.currentFavorite = remoteFav
                        updated = true
                    }
                    if (!ratingPending && remoteRating != null && current.currentRating != remoteRating.coerceIn(0, 5)) {
                        current.currentRating = remoteRating.coerceIn(0, 5)
                        updated = true
                    }
                    if (updated) current.publish?.invoke()
                }
            }
        }

        fun publish() {
            if (attached !== current || !isEnabled()) return
            val song = library.current
            refreshFeedbackIfNeeded(song)
            val player = library.player
            val playing = player.playWhenReady &&
                player.playbackState != Player.STATE_ENDED &&
                (player.playerError == null || library.reconnecting.value)
            val durationMs = (
                library.duration.takeIf { it > 0L }
                    ?: song?.durationSeconds?.takeIf { it > 0.0 }?.let { (it * 1000.0).toLong() }
                    ?: 0L
                ).coerceAtLeast(0L)
            val snapshot = PlaybackSnapshot(
                trackId = song?.id.orEmpty().take(256),
                title = song?.title.orEmpty().take(256),
                artist = song?.artist.orEmpty().take(256),
                album = song?.album.orEmpty().take(256),
                isPlaying = playing,
                durationMs = durationMs,
                isFavorite = current.currentFavorite,
                rating = current.currentRating.coerceIn(0, 5),
                guestDj = library.guestDJ.value.key,
            )
            val trackChanged = snapshot.trackId.isNotEmpty() && snapshot.trackId != lastTrackId
            val stateChanged = snapshot != lastSnapshot
            if (trackChanged) {
                lastTrackId = snapshot.trackId
                emitEvent(EventKind.TrackChanged, snapshot)
            } else if (song == null) {
                lastTrackId = null
            }
            if (stateChanged) {
                lastSnapshot = snapshot
                emitEvent(EventKind.PlaybackStateChanged, snapshot)
            }
        }
        current.publish = ::publish

        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = publish()
        }
        library.player.addListener(listener)
        val observation = scope.launch {
            launch {
                merge(
                    library.guestDJ,
                    library.occurrence,
                    library.reconnecting,
                    library.preview.status.map { it != null }.distinctUntilChanged(),
                ).collect { publish() }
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
                            publish()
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
                        publish()
                    }
                }
            }
        }
        publish()

        return AutoCloseable {
            observation.cancel()
            current.feedbackFetchJob?.cancel()
            library.player.removeListener(listener)
            if (attached === current) {
                playbackJob?.cancel()
                playbackJob = null
                feedbackJob?.cancel()
                feedbackJob = null
                attached = null
            }
        }
    }

    fun dispatch(command: Command): Boolean {
        if (!isEnabled()) return false
        val current = attached ?: return false
        execute(current, command)
        return true
    }

    /**
     * Dispatches immediately if [PlaybackService] is attached; otherwise binds briefly to restore
     * the remembered session for playback-initiating commands before invoking [onDone].
     */
    fun dispatchOrRestore(context: Context, command: Command, onDone: () -> Unit) {
        if (!isEnabled()) {
            onDone()
            return
        }
        attached?.let {
            execute(it, command)
            onDone()
            return
        }
        val app = context.applicationContext
        if (!app.afterFirstUnlock() || !DeviceVault(app).hasStoredData() || !shouldWakeService(command)) {
            onDone()
            return
        }
        val connected = CompletableDeferred<PlaybackService>()
        var bound = false
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete((binder as PlaybackService.Local).host)
            }

            override fun onServiceDisconnected(name: ComponentName) {
                connected.cancel()
            }

            override fun onBindingDied(name: ComponentName) {
                connected.cancel()
            }

            override fun onNullBinding(name: ComponentName) {
                connected.cancel()
            }
        }
        bound = try {
            app.bindService(PlaybackService.intent(app), connection, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            false
        }
        if (!bound) {
            onDone()
            return
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            try {
                withTimeoutOrNull(8_000) {
                    val service = connected.await()
                    service.restore()
                    service.catalog?.ready() ?: attached?.library?.awaitQueueRestore()
                    val target = attached ?: return@withTimeoutOrNull
                    execute(target, command)
                    playbackJob?.join()
                    val player = target.library.player
                    while (isActive && player.playWhenReady && !player.isPlaying && player.playerError == null) {
                        delay(100)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Leave unauthenticated or unavailable state untouched.
            } finally {
                if (bound) runCatching { app.unbindService(connection) }
                scope.cancel()
                onDone()
            }
        }
    }

    private fun shouldWakeService(command: Command): Boolean = when (command) {
        Command.Play, Command.PlayPause, is Command.PlayQuery, Command.StartRadio -> true
        else -> false
    }

    private fun execute(target: Attachment, command: Command) {
        val library = target.library
        val session = target.session
        when (command) {
            Command.PlayPause -> library.toggle()
            Command.Play -> library.resume()
            Command.Pause -> {
                library.cancelPlayRequest()
                library.player.pause()
            }
            Command.Next -> library.next()
            Command.Previous -> library.previous()
            Command.Stop -> {
                library.cancelPlayRequest()
                library.player.pause()
                library.player.stop()
            }
            is Command.SetMusicEq -> {
                if (library.preferences.hasListener && (command.preset == null || command.preset in SoundSettings.presets)) {
                    library.setMusicPreset(command.preset)
                }
            }
            is Command.SetGuestDj -> {
                val offline = session.offlineOnly || library.preferences.offlineOnly.value || library.downloads?.online == false
                val effective = if (offline && command.mode.requiresNetwork) {
                    GuestDJMode.OfflineLocal
                } else {
                    command.mode
                }
                library.setGuestDJ(effective)
            }
            is Command.SetSleepTimer -> {
                if (command.endOfTrack) {
                    library.sleep.start(count = 1, minutes = false, finish = false)
                } else {
                    val minutes = command.minutes ?: return
                    if (minutes <= 0) library.sleep.cancel()
                    else library.sleep.start(count = minutes.coerceIn(1, 240), minutes = true, finish = false)
                }
            }
            Command.ToggleFavorite -> {
                val track = library.current ?: return
                val store = library.downloads
                feedbackJob?.cancel()
                feedbackJob = target.scope.launch {
                    runCatching {
                        if (store != null && store.status.value.ready && store.keepsFeedback(track.id)) {
                            val currentFav = store.feedback.value[track.id, FeedbackField.Favorite]?.value == 1
                            store.edit(track.id, FeedbackField.Favorite, if (currentFav) 0 else 1)
                        } else if (!session.offlineOnly && store?.online != false) {
                            val currentFav = runCatching { session.favoriteStatus(track) }.getOrNull() ?: target.currentFavorite
                            val updated = session.favorite(track, !currentFav)
                            if (attached === target && target.feedbackTrackId == track.id) {
                                target.currentFavorite = updated
                                target.publish?.invoke()
                            }
                        }
                    }
                }
            }
            is Command.SetRating -> {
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
                                target.publish?.invoke()
                            }
                        }
                    }
                }
            }
            Command.StartRadio -> {
                val track = library.current ?: return
                if (session.offlineOnly || library.preferences.offlineOnly.value || library.downloads?.online == false) {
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
            is Command.PlayQuery -> {
                val term = QuickMusic.searchTerm(command.query) ?: return
                val block = when (command.kind) {
                    QueryKind.Artist -> LibraryBlock.Artists
                    QueryKind.Album -> LibraryBlock.Albums
                    QueryKind.Playlist -> LibraryBlock.Playlists
                    QueryKind.Track, null -> LibraryBlock.Tracks
                }
                playbackJob?.cancel()
                playbackJob = target.scope.launch {
                    val choice = resolveQuery(target, term, block) ?: return@launch
                    if (!target.scope.isActive) return@launch
                    val offline = session.offlineOnly || library.preferences.offlineOnly.value || library.downloads?.online == false
                    if (!choice.downloaded && offline) return@launch
                    library.play(choice.tracks, choice.index, choice.next)
                }
            }
        }
    }

    private suspend fun resolveQuery(
        target: Attachment,
        term: String,
        block: LibraryBlock,
    ): QuickSelection? {
        val home = HomeModel(target.context.getSharedPreferences("home", Context.MODE_PRIVATE))
        if (!home.canEdit && !target.session.offlineOnly && target.library.downloads?.online != false) {
            runCatching { home.connect(target.session, rememberedPhone = true) }
        }
        val downloads = target.library.downloads?.let { store ->
            val state = store.status.value.takeIf { it.ready } ?: return@let null
            DownloadedLibrary(state.songs.map { it.track }, state.index, store.feedback.value, state.played.orEmpty())
        }
        val layout = home.savedLayout()
        val rows = runCatching {
            QuickMusic.Search(term, block).load(target.session, layout, downloads)
        }.getOrNull().orEmpty()
        val first = rows.firstOrNull() ?: return null
        first.selection?.let { return it }
        val folder = first.folder ?: return null
        val nested = runCatching {
            folder.load(target.session, layout, downloads)
        }.getOrNull().orEmpty()
        nested.firstNotNullOfOrNull { it.selection }?.let { return it }
        val subFolder = nested.firstNotNullOfOrNull { it.folder } ?: return null
        return runCatching {
            subFolder.load(target.session, layout, downloads)
        }.getOrNull().orEmpty().firstNotNullOfOrNull { it.selection }
    }
}
