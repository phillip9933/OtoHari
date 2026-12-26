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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
    // A pin can predate the phone's first visit to Playlists. Share one summary
    // request per shelf per visit to Pins, only for covers missing from the gallery.
    private val pinCovers = mutableMapOf<HomeShelf, Deferred<Map<String, CollectionArt>>>()

    private suspend fun pinArt(pin: Pin): List<String> {
        val shelf = when (pin.kind) {
            Kind.Playlist -> HomeShelf.Playlists
            Kind.Smart -> HomeShelf.Smart
            else -> return emptyList()
        }
        val read = pinCovers.getOrPut(shelf) {
            scope.async {
                if (account.offlineOnly || carLayout.offlineOnly || !carLayout.showArtwork) return@async emptyMap()
                withTimeoutOrNull(3_000) {
                    account.homeBoard(listOf(shelf)).picks.associate { it.pin.key to it.art }
                }.orEmpty()
            }
        }
        return read.await()[pin.key]?.parts.orEmpty()
    }

    private suspend fun thumbnail(row: QuickRow): android.graphics.Bitmap? {
        val local = carLayout.offlineOnly || account.offlineOnly || row.folder?.isDownloadedCollection == true
        row.selection?.let { return audio.queueThumbnail(it.song, cacheOnly = local || it.downloaded) }
        val pin = row.homePin
        if (pin != null && pin.kind == Kind.Album) return audio.albumThumbnail(pin.id, cacheOnly = local)
        val owner = home.storageKey
        val custom = PlaylistArtwork.key(owner, pin) ?: ArtistPortrait.key(owner, pin, null)
        if (owner != null && custom != null) {
            audio.collectionThumbnail("device:$custom", cacheOnly = true) {
                Portraits(context, owner).read(custom)
            }?.let { return it }
        }
        if (pin != null && pin.kind == Kind.Artist) {
            return audio.collectionThumbnail("artist:${pin.id}", local) { offline ->
                if (offline || carLayout.offlineOnly) account.cachedArtwork("", pin, null)
                else account.artistImage(pin)
            }
        }
        val parts = row.art.parts.ifEmpty { pin?.let { home.gallery.art(it.key).parts }.orEmpty() }
            .ifEmpty { if (!local && pin != null) pinArt(pin) else emptyList() }
        // One good tile is enough for the small car display. Never load the playlist's songs.
        for (part in parts.take(4)) {
            val cacheOnly = local || carLayout.offlineOnly
            val image = if (part.startsWith("album:")) {
                audio.albumThumbnail(part.removePrefix("album:"), cacheOnly)
            } else audio.collectionThumbnail(part, cacheOnly) { offline ->
                audio.downloads?.cover("/art/$part") ?: if (offline || carLayout.offlineOnly)
                    account.cachedArtwork("", null, part) else account.artwork(part)
            }
            if (image != null) return image
        }
        return null
    }

    val artwork = CarArtwork(scope, handles) { row ->
        val cover = try {
            if (carLayout.showArtwork) withTimeoutOrNull(8_000) { thumbnail(row) } else null
        } catch (cancel: CancellationException) { throw cancel }
          catch (_: java.io.IOException) { null }
        cover ?: withContext(Dispatchers.Default) { context.carPlaceholder(row) }
    }
    private var sequence = 0L
    private var pending: Pending? = null
    private class Pending(val id: String, val queue: Long, val choice: QuickSelection, val offset: Long)
    private var attachedSession: MediaSession? = null
    private var currentFavorite: Boolean? = null
    private var currentRating: Int? = null
    private var feedbackTrackId: String? = null
    private var favoriteJob: Job? = null
    private var ratingJob: Job? = null
    private var radioJob: Job? = null
    private var observerJob: Job? = null
    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            refreshFeedbackForCurrent()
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
        refreshFeedbackForCurrent()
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
            launch {
                audio.guestDJ.collect { publishCustomLayout() }
            }
            launch {
                audio.preferences.offlineOnly.collect { publishCustomLayout() }
            }
            audio.downloads?.let { store ->
                launch {
                    store.status.map { it.ready }.distinctUntilChanged().collect { ready ->
                        if (ready) {
                            refreshFeedbackForCurrent()
                            publishCustomLayout()
                        }
                    }
                }
                launch {
                    store.feedback.collect { ledger ->
                        val track = audio.current
                        if (track != null && store.status.value.ready && feedbackTrackId == track.id) {
                            ledger[track.id, FeedbackField.Favorite]?.let { currentFavorite = it.value == 1 }
                            ledger[track.id, FeedbackField.Rating]?.let { currentRating = it.value }
                        }
                        publishCustomLayout()
                    }
                }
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
            if (folder === QuickMusic.Pins) pinCovers.clear()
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
        val offline = isOfflineMode(layout)
        return layout.normalizedActions.map { action ->
            when (action) {
                CarAction.Favorite -> CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                    .setCustomIconResId(if (currentFavorite == true) R.drawable.oh_heart_filled else R.drawable.oh_heart)
                    .setDisplayName(if (currentFavorite == true) "Unfavorite" else "Favorite")
                    .setSessionCommand(SessionCommand(CMD_FAVORITE, Bundle.EMPTY))
                    .setEnabled(track != null)
                    .build()
                CarAction.Rate -> {
                    val rating = (currentRating ?: 0).coerceIn(0, 5)
                    CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                        .setCustomIconResId(if (rating > 0) R.drawable.oh_star_filled else R.drawable.oh_star)
                        .setDisplayName(if (rating > 0) "Rated ${rating}★" else "Rate song")
                        .setSessionCommand(SessionCommand(CMD_RATE, Bundle.EMPTY))
                        .setEnabled(track != null)
                        .build()
                }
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
                CarAction.TrackRadio -> if (offline) {
                    val djActive = audio.guestDJ.value == GuestDJMode.OfflineLocal
                    CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                        .setCustomIconResId(if (djActive) R.drawable.oh_disc_3 else R.drawable.oh_radio)
                        .setDisplayName(if (djActive) "Offline Picks on" else "Offline Picks")
                        .setSessionCommand(SessionCommand(CMD_RADIO, Bundle.EMPTY))
                        .setEnabled(djActive || track != null)
                        .build()
                } else {
                    val radioActive = audio.stationStatus.value != null
                    CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                        .setCustomIconResId(R.drawable.oh_radio)
                        .setDisplayName(if (radioActive) "Radio on" else "Track radio")
                        .setSessionCommand(SessionCommand(CMD_RADIO, Bundle.EMPTY))
                        .setEnabled(track?.pin()?.libraryRadio != null)
                        .build()
                }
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

    private fun isOfflineMode(layout: CarLayout = carLayout): Boolean =
        account.offlineOnly || layout.offlineOnly || audio.preferences.offlineOnly.value || audio.downloads?.online == false

    private fun publishCustomLayout() {
        attachedSession?.setCustomLayout(customButtons())
    }

    private fun refreshFeedbackForCurrent() {
        favoriteJob?.cancel()
        ratingJob?.cancel()
        val track = audio.current
        feedbackTrackId = track?.id
        if (track == null) {
            currentFavorite = null
            currentRating = null
            return
        }
        val store = audio.downloads
        if (store != null && store.status.value.ready) {
            currentFavorite = store.feedback.value[track.id, FeedbackField.Favorite]?.let { it.value == 1 }
            currentRating = store.feedback.value[track.id, FeedbackField.Rating]?.value
        } else {
            currentFavorite = null
            currentRating = null
        }
        if (account.offlineOnly || audio.downloads?.online == false) return
        favoriteJob = scope.launch {
            val remote = try { account.favoriteStatus(track) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null }
            if (feedbackTrackId == track.id && remote != null) {
                currentFavorite = remote
                publishCustomLayout()
            }
        }
        ratingJob = scope.launch {
            val remote = try { account.rating(track) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null }
            if (feedbackTrackId == track.id && remote != null) {
                currentRating = remote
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
            .add(SessionCommand(CMD_RATE, Bundle.EMPTY))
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
                val store = audio.downloads
                val localFeedback = store != null && store.status.value.ready && store.keepsFeedback(track.id)
                if (!localFeedback && (account.offlineOnly || audio.downloads?.online == false)) {
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                }
                val target = currentFavorite != true
                currentFavorite = target
                publishCustomLayout()
                if (store != null && localFeedback) {
                    scope.launch { runCatching { store.edit(track.id, FeedbackField.Favorite, if (target) 1 else 0) } }
                } else {
                    favoriteJob?.cancel()
                    favoriteJob = scope.launch {
                        val result = runCatching { account.favorite(track, target) }.getOrNull()
                        if (feedbackTrackId == track.id && result != null) {
                            currentFavorite = result
                            publishCustomLayout()
                        }
                    }
                }
            }
            CMD_RATE -> {
                val track = audio.current ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                val store = audio.downloads
                val localFeedback = store != null && store.status.value.ready && store.keepsFeedback(track.id)
                if (!localFeedback && (account.offlineOnly || audio.downloads?.online == false)) {
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                }
                val target = if (args.containsKey(EXTRA_STARS)) {
                    args.getInt(EXTRA_STARS).coerceIn(0, 5)
                } else {
                    val current = (currentRating ?: 0).coerceIn(0, 5)
                    if (current < 5) current + 1 else 0
                }
                currentRating = target
                publishCustomLayout()
                if (store != null && localFeedback) {
                    scope.launch { runCatching { store.edit(track.id, FeedbackField.Rating, target) } }
                } else {
                    ratingJob?.cancel()
                    ratingJob = scope.launch {
                        val result = runCatching { account.rate(track, target) }.getOrNull()
                        if (feedbackTrackId == track.id && result != null) {
                            currentRating = result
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
                if (isOfflineMode()) {
                    val djActive = audio.guestDJ.value == GuestDJMode.OfflineLocal
                    if (!djActive && audio.current == null) {
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                    }
                    audio.setGuestDJ(if (djActive) GuestDJMode.Off else GuestDJMode.OfflineLocal)
                    publishCustomLayout()
                } else {
                    val track = audio.current ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                    val pin = track.pin().libraryRadio
                        ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
                    radioJob?.cancel()
                    radioJob = scope.launch {
                        val planned = try {
                            account.openRadio(pin)
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            if (scope.isActive && audio.downloads != null) {
                                audio.setGuestDJ(GuestDJMode.OfflineLocal)
                                publishCustomLayout()
                            }
                            return@launch
                        }
                        if (scope.isActive && planned.isNotEmpty()) {
                            val combined = listOf(track) + planned.filterNot { it.id == track.id }
                            audio.startStation(Station(pin), combined, 0)
                            publishCustomLayout()
                        }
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
        ratingJob?.cancel()
        radioJob?.cancel()
        scope.cancel()
        pending = null
        handles.clear()
    }

    companion object {
        internal const val CMD_FAVORITE = "app.otohari.car.FAVORITE"
        internal const val CMD_RATE = "app.otohari.car.RATE"
        internal const val CMD_SHUFFLE = "app.otohari.car.SHUFFLE"
        internal const val CMD_REPEAT = "app.otohari.car.REPEAT"
        internal const val CMD_RADIO = "app.otohari.car.RADIO"
        internal const val CMD_SPEED = "app.otohari.car.SPEED"
        internal const val EXTRA_STARS = "stars"
    }
}
