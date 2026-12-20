package app.otohari.listening

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.content.pm.PackageInfoCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

// AndroidX Car App's Android Auto Release certificate, also used in the shipping phone client.
private val autoSigner = "fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf"
    .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

internal fun Context.verifiedAuto(name: String, uid: Int): Boolean {
    if (name != "com.google.android.projection.gearhead" || uid < 0) return false
    return try {
        packageManager.getApplicationInfo(name, 0).uid == uid && PackageInfoCompat.hasSignatures(
            packageManager, name, mapOf(autoSigner to PackageManager.CERT_INPUT_SHA256), Build.VERSION.SDK_INT < 28)
    } catch (_: PackageManager.NameNotFoundException) { false }
      catch (_: SecurityException) { false }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class CarCatalog(private val context: Context, private val account: DroppedNeedle.Session,
                          private val audio: LibraryPlayer) : TransportOnly(audio) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val home = HomeModel(context.getSharedPreferences("home", Context.MODE_PRIVATE))
    private val starting = Mutex()
    val bitmapLoader get() = audio.bitmapLoader
    private val handles = CarRows()
    val artwork = CarArtwork(scope, handles) { row ->
        val song = row.selection?.song
        if (song != null) audio.queueThumbnail(song)
        else audio.albumThumbnail(requireNotNull(row.homePin).id)
    }
    private var sequence = 0L
    private var pending: Pending? = null
    private class Pending(val id: String, val queue: Long, val choice: QuickSelection, val offset: Long)
    private var attachedSession: MediaSession? = null
    private var currentFavorite: Boolean? = null
    private var favoriteTrackId: String? = null
    private var favoriteJob: Job? = null
    private var radioJob: Job? = null
    private var observerJob: Job? = null
    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            refreshFavoriteForCurrent()
            publishCustomLayout()
        }
        override fun onRepeatModeChanged(repeatMode: Int) { publishCustomLayout() }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { publishCustomLayout() }
        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
            publishCustomLayout()
        }
    }

    val carLayout: CarLayout get() = audio.preferences.carLayout.value

    fun attachSession(session: MediaSession, onLayoutChanged: () -> Unit) {
        attachedSession = session
        audio.player.removeListener(playerListener)
        audio.player.addListener(playerListener)
        refreshFavoriteForCurrent()
        publishCustomLayout()
        observerJob?.cancel()
        observerJob = scope.launch {
            launch {
                audio.preferences.carLayout.collect {
                    publishCustomLayout()
                    onLayoutChanged()
                }
            }
            launch {
                audio.upcoming.collect { publishCustomLayout() }
            }
            launch {
                audio.stationStatus.collect { publishCustomLayout() }
            }
        }
    }

    suspend fun ready() = starting.withLock {
        check(scope.isActive)
        if (!home.canEdit) {
            home.connect(account, rememberedPhone = true)
            check(scope.isActive)
            home.storageKey?.let(audio::connectQueue)
        }
        audio.awaitQueueRestore()
        check(scope.isActive)
    }

    /** A cold media key may resume a checkpoint, never a later choice made while it loads. */
    suspend fun resumeHeadset(allowed: () -> Boolean) {
        if (!scope.isActive || audio.preview.status.value != null || audio.player.playWhenReady ||
            audio.speakers?.connected == true || pending != null) return
        val request = audio.requestPlay()
        val origin = audio.queueID
        val version = sequence
        try {
            ready()
            val song = audio.current ?: return
            val files = audio.downloads ?: return
            val inventory = files.status.first { it.ready }
            currentCoroutineContext().ensureActive()
            if (account.offlineOnly && inventory.songs.none { it.track.id == song.id }) return
            if (scope.isActive && allowed() && version == sequence && origin == audio.queueID &&
                audio.current === song && !audio.player.playWhenReady && audio.preview.status.value == null &&
                audio.speakers?.connected != true && audio.acceptPlay(request)) audio.resume()
        } finally {
            audio.acceptPlay(request)
        }
    }

    suspend fun refreshDownloads() {
        val store = audio.downloads ?: return
        withTimeout(30_000) { store.status.first { it.ready } }
        if (!store.canRefreshInBackground()) return
        ready()
        if (home.storageKey != null && scope.isActive) {
            store.refreshInBackground(home.savedLayout().smart, home.savedFilters())
        }
    }

    private fun saved(): DownloadedLibrary? {
        val files = audio.downloads ?: return null
        val state = files.status.value.takeIf { it.ready } ?: return null
        return DownloadedLibrary(state.songs.map { it.track }, state.index, files.feedback.value, state.played.orEmpty())
    }

    suspend fun children(id: String, root: String, limit: Int): List<Pair<String, QuickRow>> {
        ready()
        val layout = carLayout
        val rows = if (id == root) {
            QuickMusic.carRoots(limit, audio.downloads != null, account.offlineOnly, layout)
        } else {
            val folder = requireNotNull(handles[id]?.folder)
            if (folder === QuickMusic.Queue) {
                QuickMusic.queueRows(audio.queue, audio.player.currentMediaItemIndex)
            } else {
                val downloads = if (folder === QuickMusic.Library || folder is QuickMusic.Files) saved() else null
                folder.load(account, home.savedLayout(), downloads,
                    discover = if (folder === QuickMusic.Discover) home.savedDiscover() else home.discover,
                    filters = if (folder === QuickMusic.Library) home.savedFilters() else emptyList(),
                    displays = if (folder === QuickMusic.Library) home.savedDisplays() else emptyMap())
            }
        }
        currentCoroutineContext().ensureActive()
        check(scope.isActive)
        return handles.publish(rows, id == root)
    }

    fun item(id: String) = handles[id]

    internal fun customButtons(): List<CommandButton> {
        val layout = carLayout
        val track = audio.current
        val offline = account.offlineOnly || layout.offlineOnly
        return layout.normalizedActions.map { action ->
            when (action) {
                CarAction.Favorite -> CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                    .setCustomIconResId(if (currentFavorite == true) R.drawable.oh_heart_filled else R.drawable.oh_heart)
                    .setDisplayName(if (currentFavorite == true) "Unfavorite" else "Favorite")
                    .setSessionCommand(SessionCommand(CMD_FAVORITE, Bundle.EMPTY))
                    .setEnabled(track != null)
                    .build()
                CarAction.Shuffle -> CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                    .setCustomIconResId(R.drawable.oh_shuffle)
                    .setDisplayName(if (audio.upcoming.value.shuffled) "Shuffle on" else "Shuffle")
                    .setSessionCommand(SessionCommand(CMD_SHUFFLE, Bundle.EMPTY))
                    .setEnabled(audio.queue.size > 1 && audio.stationStatus.value == null)
                    .build()
                CarAction.Repeat -> {
                    val mode = audio.player.repeatMode
                    CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                        .setCustomIconResId(if (mode == Player.REPEAT_MODE_ONE) R.drawable.oh_repeat_1 else R.drawable.oh_repeat)
                        .setDisplayName(when (mode) {
                            Player.REPEAT_MODE_ONE -> "Repeat one"
                            Player.REPEAT_MODE_ALL -> "Repeat all"
                            else -> "Repeat off"
                        })
                        .setSessionCommand(SessionCommand(CMD_REPEAT, Bundle.EMPTY))
                        .setEnabled(true)
                        .build()
                }
                CarAction.TrackRadio -> CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                    .setCustomIconResId(R.drawable.oh_radio)
                    .setDisplayName("Track radio")
                    .setSessionCommand(SessionCommand(CMD_RADIO, Bundle.EMPTY))
                    .setEnabled(track?.pin()?.libraryRadio != null && !offline)
                    .build()
                CarAction.Speed -> {
                    val rate = audio.preferences.speed.value
                    CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                        .setCustomIconResId(R.drawable.oh_gauge)
                        .setDisplayName("Speed ${speedLabel(rate)}")
                        .setSessionCommand(SessionCommand(CMD_SPEED, Bundle.EMPTY))
                        .setEnabled(track != null)
                        .build()
                }
            }
        }
    }

    private fun publishCustomLayout() {
        attachedSession?.setCustomLayout(customButtons())
    }

    private fun refreshFavoriteForCurrent() {
        favoriteJob?.cancel()
        val track = audio.current
        favoriteTrackId = track?.id
        if (track == null) {
            currentFavorite = null
            return
        }
        val store = audio.downloads
        currentFavorite = if (store != null && store.status.value.ready) {
            store.feedback.value[track.id, FeedbackField.Favorite]?.let { it.value == 1 }
        } else null
        if (account.offlineOnly) return
        favoriteJob = scope.launch {
            val remote = try { account.favoriteStatus(track) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null }
            if (favoriteTrackId == track.id && remote != null) {
                currentFavorite = remote
                publishCustomLayout()
            }
        }
    }

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        if (!context.verifiedAuto(controller.packageName, controller.uid)) return super.onConnect(session, controller)
        val commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .remove(Player.COMMAND_SET_SHUFFLE_MODE)
            .build()
        val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            .add(SessionCommand(CMD_FAVORITE, Bundle.EMPTY))
            .add(SessionCommand(CMD_SHUFFLE, Bundle.EMPTY))
            .add(SessionCommand(CMD_REPEAT, Bundle.EMPTY))
            .add(SessionCommand(CMD_RADIO, Bundle.EMPTY))
            .add(SessionCommand(CMD_SPEED, Bundle.EMPTY))
            .build()
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(sessionCommands)
            .setAvailablePlayerCommands(commands)
            .setCustomLayout(customButtons())
            .build()
    }

    override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                 customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
        if (!scope.isActive || (!context.verifiedAuto(controller.packageName, controller.uid) &&
                controller.uid != android.os.Process.myUid())) {
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_PERMISSION_DENIED))
        }
        when (customCommand.customAction) {
            CMD_FAVORITE -> {
                val track = audio.current ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                val target = currentFavorite != true
                currentFavorite = target
                publishCustomLayout()
                val store = audio.downloads
                if (store != null && store.status.value.ready && store.keepsFeedback(track.id)) {
                    scope.launch { runCatching { store.edit(track.id, FeedbackField.Favorite, if (target) 1 else 0) } }
                } else if (!account.offlineOnly) {
                    favoriteJob?.cancel()
                    favoriteJob = scope.launch {
                        val result = runCatching { account.favorite(track, target) }.getOrNull()
                        if (favoriteTrackId == track.id && result != null) {
                            currentFavorite = result
                            publishCustomLayout()
                        }
                    }
                }
            }
            CMD_SHUFFLE -> {
                audio.toggleShuffle()
                publishCustomLayout()
            }
            CMD_REPEAT -> {
                val next = when (audio.player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                audio.player.repeatMode = next
                publishCustomLayout()
            }
            CMD_RADIO -> {
                val track = audio.current ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                val pin = track.pin().libraryRadio
                    ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                if (account.offlineOnly || carLayout.offlineOnly) {
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                }
                radioJob?.cancel()
                radioJob = scope.launch {
                    val planned = runCatching { account.openRadio(pin) }.getOrNull().orEmpty()
                    if (scope.isActive && planned.isNotEmpty()) {
                        val combined = listOf(track) + planned.filterNot { it.id == track.id }
                        audio.startStation(Station(pin), combined, 0)
                        publishCustomLayout()
                    }
                }
            }
            CMD_SPEED -> {
                val cycle = listOf(1f, 1.25f, 1.5f, 2f, .75f)
                val current = audio.preferences.speed.value
                val next = cycle.indexOf(current).let { if (it >= 0) cycle[(it + 1) % cycle.size] else 1f }
                audio.setSpeed(next)
                publishCustomLayout()
            }
            else -> return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
                                 mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> =
        Futures.immediateFailedFuture(SecurityException("Queue edits unavailable"))

    private suspend fun resolveVoice(term: String) =
        QuickMusic.voice(term).load(account, home.savedLayout(), if (account.offlineOnly || carLayout.offlineOnly) saved() else null).firstOrNull()?.selection

    suspend fun playVoice(term: String) {
        val origin = audio.queueID
        val version = ++sequence
        pending = null
        ready()
        val choice = resolveVoice(term) ?: return
        currentCoroutineContext().ensureActive()
        if (!scope.isActive || version != sequence || audio.queueID != origin || !available(choice)) return
        audio.play(choice.tracks, choice.index, choice.next)
        // Keep the service bound until Media3 has had time to start foreground playback.
        while (scope.isActive && audio.player.playWhenReady && !audio.player.isPlaying && audio.player.playerError == null) {
            delay(100)
        }
    }

    override fun onSetMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
                                 startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (!scope.isActive || !context.verifiedAuto(controller.packageName, controller.uid) || mediaItems.size != 1)
            return Futures.immediateFailedFuture(SecurityException("Unavailable selection"))
        val request = mediaItems.single()
        val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val origin = audio.queueID
        val version = ++sequence
        pending = null
        val job = scope.launch {
            try {
                ready()
                val term = request.requestMetadata.searchQuery
                val choice = if (term == null) handles[request.mediaId]?.selection
                    else resolveVoice(term)
                ensureActive()
                check(choice != null && sequence == version && audio.queueID == origin && !result.isCancelled && available(choice))
                val id = UUID.randomUUID().toString()
                pending = Pending(id, origin, choice, startPositionMs)
                result.set(MediaSession.MediaItemsWithStartPosition(listOf(MediaItem.Builder().setMediaId(id).build()), 0, 0))
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { result.setException(IllegalStateException("Reopen the list and select a track.")) }
        }
        job.invokeOnCompletion { if (it != null) result.cancel(false) }
        return result
    }

    private fun available(choice: QuickSelection): Boolean = if (!choice.downloaded) !account.offlineOnly else
        audio.downloads?.status?.value?.let { state ->
            state.ready && choice.available(state.songs.mapTo(hashSetOf()) { it.track.id })
        } == true

    // Media3 calls a setter and then prepare/play. Only consume our own one-use handle, never a host URI.
    private fun commit(items: List<MediaItem>) {
        val expected = pending ?: return
        if (items.singleOrNull()?.mediaId != expected.id) return
        pending = null
        if (scope.isActive && audio.queueID == expected.queue && available(expected.choice)) {
            audio.prepareCarSelection(expected.choice, expected.offset)
        }
    }

    val transport: Player = object : QueueTransport(audio) {
        override fun setMediaItem(item: MediaItem) = commit(listOf(item))
        override fun setMediaItem(item: MediaItem, resetPosition: Boolean) = commit(listOf(item))
        override fun setMediaItem(item: MediaItem, startPositionMs: Long) = commit(listOf(item))
        override fun setMediaItems(items: List<MediaItem>) = commit(items)
        override fun setMediaItems(items: List<MediaItem>, resetPosition: Boolean) = commit(items)
        override fun setMediaItems(items: List<MediaItem>, startIndex: Int, startPositionMs: Long) = commit(items)
    }

    fun close() {
        audio.player.removeListener(playerListener)
        attachedSession = null
        observerJob?.cancel()
        favoriteJob?.cancel()
        radioJob?.cancel()
        scope.cancel()
        pending = null
        handles.clear()
    }

    companion object {
        internal const val CMD_FAVORITE = "app.otohari.car.FAVORITE"
        internal const val CMD_SHUFFLE = "app.otohari.car.SHUFFLE"
        internal const val CMD_REPEAT = "app.otohari.car.REPEAT"
        internal const val CMD_RADIO = "app.otohari.car.RADIO"
        internal const val CMD_SPEED = "app.otohari.car.SPEED"
    }
}
