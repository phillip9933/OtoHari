package app.otohari.playback

import app.otohari.core.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock

data class FeedbackSync(val syncing: Boolean = false, val unauthorized: Boolean = false,
                        val unreadable: Boolean = false, val offline: Boolean = false, val applied: Int = 0)

data class DownloadState(
    val songs: List<SavedTrack> = emptyList(),
    val ready: Boolean = false,
    val played: List<String>? = null,
    val current: Track? = null,
    val manual: Boolean = false,
    val unfinished: List<Track> = emptyList(),
    val retryable: List<Track> = emptyList(),
    val recoveryError: Boolean = false,
    val remaining: Int = 0,
    val progress: Float = 0f,
    val message: String? = null,
    val expired: Boolean = false,
    val busy: Boolean = false,
    val index: DownloadIndex? = null
)

/** Lives with the player so a running batch survives navigation and phone rotation. */
class SavedMusic internal constructor(private val context: android.content.Context, private val session: DroppedNeedle.Session,
                                      private val network: PlaybackPreferences, http: okhttp3.OkHttpClient, private val queued: () -> Set<String>) {
    private val directory = context.noBackupFilesDir
    private val disk = OfflineLibrary(File(directory, "music-" + session.offlineScope))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val state = MutableStateFlow(DownloadState())
    val status = state.asStateFlow()
    // Index the immutable download snapshot once on first artwork read, off the UI thread.
    private class LocalSongs(val byID: Map<String, SavedTrack>) {
        val byAlbum by lazy { byID.values.groupBy { it.track.artworkId } }
    }
    @Volatile private var localSongs = LocalSongs(emptyMap())
    private var local: Map<String, SavedTrack>
        get() = localSongs.byID
        set(value) { localSongs = LocalSongs(value) }
    private val matchIO = Dispatchers.IO.limitedParallelism(1)
    private var pending: Job? = null
    private val failures = ManualDownloadFailures()
    private var usesNetwork = false
    private var index: DownloadIndex? = null
    private var pauseUntil = network.downloadPause(session.offlineScope)
    private var backgroundPolicy: ((DownloadPolicy?) -> Boolean)? = null
    private val schedulingFailed = MutableStateFlow(false)
    val scheduleUnavailable = schedulingFailed.asStateFlow()

    fun observeBackgroundPolicy(changed: (DownloadPolicy?) -> Boolean) {
        backgroundPolicy = changed
        if (state.value.ready) schedule()
    }

    private fun schedule() {
        val policy = index?.policy?.takeIf { !offlineOnly && it.scheduled }
        schedulingFailed.value = backgroundPolicy?.invoke(policy) == false && policy != null
    }

    // Called only by the phone's job. Check again after asynchronous profile and queue restore.
    fun canRefreshInBackground() = scope.isActive && state.value.ready && !state.value.busy &&
        !state.value.expired && !editStatus.value.unreadable && !offlineOnly &&
        index?.backgroundDue(System.currentTimeMillis(), pauseUntil, network.online, network.unmetered) == true

    suspend fun refreshInBackground(lists: List<DeviceList>, filters: List<FilteredSection>) {
        currentCoroutineContext().ensureActive()
        if (!canRefreshInBackground()) return
        update(lists, filters)
        val started = pending ?: return
        try { started.join() }
        catch (e: CancellationException) {
            // The OS stopped our job. Do not cancel a newer foreground transfer.
            started.cancel()
            throw e
        }
    }

    private val edits = MutableStateFlow(FeedbackLedger())
    val feedback = edits.asStateFlow()
    private val editStatus = MutableStateFlow(FeedbackSync())
    val feedbackStatus = editStatus.asStateFlow()
    private var feedbackWorker: Job? = null
    private var retryAfter = 0L
    val online get() = network.online
    val offlineOnly get() = session.offlineOnly

    fun selection(rows: List<Track>, at: Int?): QuickSelection? {
        val songs = local
        return QuickSelection.fromDownloads(rows, at) { songs[it]?.track }
    }

    fun downloaded(ids: List<String>): List<Track> {
        val songs = local
        return ids.mapNotNull { songs[it]?.track }
    }

    fun keepsFeedback(id: String) = id in local || FeedbackField.entries.any { field ->
        edits.value[id, field]?.let { it.state != FeedbackState.Confirmed } == true
    }

    private suspend fun update(transform: (FeedbackLedger) -> FeedbackLedger) {
        val result = withContext(Dispatchers.IO) { disk.updateFeedback(transform) }
        if (result.generation > edits.value.generation) edits.value = result
    }

    suspend fun observe(id: String, field: FeedbackField, value: Int, before: SongEdit?) {
        if (id in local && scope.isActive) update { it.observed(id, field, value, before) }
    }

    // Owned by the session so closing a menu cannot interrupt a tap that has been accepted.
    suspend fun edit(id: String, field: FeedbackField, value: Int) {
        scope.async {
            check(keepsFeedback(id))
            update { it.editing(id, field, value) }
            syncFeedback()
        }.await()
    }

    fun syncFeedback(manual: Boolean = false, only: String? = null) {
        if (feedbackWorker?.isActive == true || !scope.isActive || !state.value.ready) return
        if (!online) {
            if (manual) editStatus.value = editStatus.value.copy(offline = true)
            return
        }
        if (editStatus.value.offline) editStatus.value = editStatus.value.copy(offline = false)
        if (!manual && (editStatus.value.unauthorized || System.currentTimeMillis() < retryAfter)) return
        val batch = edits.value.batch(manual).filter { only == null || it.id == only }
        if (batch.isEmpty()) return
        feedbackWorker = scope.launch {
            var changed = false
            editStatus.value = editStatus.value.copy(syncing = true, unauthorized = false)
            try {
                for (edit in batch) {
                    ensureActive()
                    if (!online) break
                    if (edits.value[edit.id, edit.field] != edit) continue
                    val accepted = session.sendEdit(edit)
                    ensureActive()
                    update { it.settled(edit, accepted) }
                    if (accepted && edits.value[edit.id, edit.field]?.revision == edit.revision) changed = true
                }
                retryAfter = 0
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { editStatus.value = editStatus.value.copy(unauthorized = true) }
              catch (_: Exception) { retryAfter = System.currentTimeMillis() + 60000 }
            finally {
                val status = editStatus.value
                editStatus.value = status.copy(syncing = false, applied = status.applied + if (changed) 1 else 0)
            }
        }
    }

    init {
        scope.launch {
            withContext(Dispatchers.IO) { disk.discardPartial() }
            try { edits.value = withContext(Dispatchers.IO) { disk.loadFeedback() } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { editStatus.value = FeedbackSync(unreadable = true) }
            index = withContext(Dispatchers.IO) { runCatching { disk.loadIndex() }.getOrNull() }
            refresh(if (index == null) "Automatic download settings couldn’t be read." else null)
            schedule()
        }
    }

    private val cache = PlaybackCacheWriter(scope, disk, session::checkDownloadAccess, { track ->
        val snapshot = state.value
        val plan = snapshot.index
        plan?.policy?.takeIf { policy ->
            policy.cachePlayback && snapshot.ready && !snapshot.busy && !snapshot.expired && !offlineOnly &&
                !snapshot.recoveryError && !editStatus.value.unreadable && track.id !in local &&
                !plan.excludes(track.id) && snapshot.unfinished.none { it.id == track.id } && allowed(policy)
        }
    }, { edits.value.outstanding.mapTo(hashSetOf()) { it.id } }) { saved ->
        local = saved.associateBy { it.track.id }
        state.value = state.value.copy(songs = saved, played = state.value.played?.filter { it in local })
    }
    private val ahead = QueueReadAhead(scope, network, disk, cache, status,
        AheadTransfer(http, disk, session::downloadRequest), { local }) { saved ->
        local = saved.associateBy { it.track.id }
        state.value = state.value.copy(songs = saved, played = state.value.played?.filter { it in local })
    }

    internal fun followQueue(queue: List<Track>, current: Int, one: Boolean, all: Boolean, sleep: Int) {
        ahead.follow(queue, current, one, all, sleep, !editStatus.value.unreadable && !offlineOnly)
    }

    private var lastPlayed: AudioEntry? = null

    internal fun observePlayback(current: AudioEntry?, next: AudioEntry?, playing: Boolean) {
        cache.observe(current, next, playing)
        if (lastPlayed !== current) lastPlayed = null
        if (playing && current != null && lastPlayed == null) {
            lastPlayed = current
            local[current.track.id]?.takeIf { it.cached }?.let { saved ->
                scope.launch(Dispatchers.IO) { runCatching { disk.touchCache(saved) } }
            }
        }
    }

    internal fun capture(entry: AudioEntry) = cache.capture(entry)

    fun clearPlaybackCache() = runBatch(network = false) {
        ahead.clear()
        cache.invalidate()
        val keep = cache.protectedIDs()
        val cleared = withContext(Dispatchers.IO) { disk.trimCache(0L, keep) }
        if (cleared) "Playback cache cleared." else "Kept songs in use or waiting to sync edits."
    }

    internal fun playable(id: String) = local[id]?.takeIf { it.file.length() == it.bytes }
    internal fun file(id: String) = playable(id)?.file

    private suspend fun refresh(message: String? = null, expired: Boolean = false) {
        val (saved, played) = withContext(Dispatchers.IO) {
            val songs = disk.scan()
            songs to runCatching { disk.loadPlayed(songs) }.getOrElse { emptyList() }
        }
        local = saved.associateBy { it.track.id }
        val unfinished = withContext(Dispatchers.IO) { runCatching { disk.manualQueue(local.keys) }.getOrNull() }
        state.value = DownloadState(saved, true, played = played, message = message, expired = expired, index = index,
            unfinished = unfinished.orEmpty(), recoveryError = unfinished == null,
            retryable = unfinished?.let(failures::remaining).orEmpty())
    }

    suspend fun matches(list: DeviceList) = withContext(matchIO) { disk.matches(list) }

    fun rememberMatches(list: DeviceList, tracks: List<Track>) {
        scope.launch(matchIO) {
            runCatching { disk.rememberMatches(list, tracks) }
        }
    }

    internal fun waveform(id: String) = local[id]?.let(disk::savedWaveform)

    private suspend fun prepareWaveform(song: SavedTrack) {
        if (index?.policy?.waveforms != true) return
        val duration = song.track.durationSeconds?.takeIf { it > 0 && it <= 3600 } ?: return
        // This decoder can only open the completed file. Never retry the stream for a download companion.
        val reader = WaveformReader { _, ms, job -> decodeWaveform(song.file, ms, job) }
        val peaks = reader.read(song.track, (duration * 1000).toLong())
        if (peaks.isNotEmpty()) withContext(Dispatchers.IO) {
            ensureActive()
            runCatching { disk.saveWaveform(song, peaks) }
        }
    }

    suspend fun refreshLyrics(track: Track): List<LyricLine> {
        check(!offlineOnly && scope.isActive)
        val saved = local[track.id]
        val lines = session.lyrics(track, refresh = true)
        if (saved != null) withContext(Dispatchers.IO) {
            ensureActive()
            if (scope.isActive && local[track.id]?.file == saved.file) {
                // A removed or replaced download must not receive a late response.
                runCatching { if (lines.isEmpty()) disk.removeLyrics(saved) else disk.saveLyrics(saved, lines) }
            }
        }
        return lines
    }

    suspend fun lyrics(track: Track): List<LyricLine>? = withContext(Dispatchers.IO) {
        local[track.id]?.let(disk::savedLyrics)
    }

    suspend fun cover(track: Track): ByteArray? = withContext(Dispatchers.IO) {
        local[track.id]?.let(disk::savedCover) ?: cover(track.artworkId)
    }

    suspend fun cover(albumId: String): ByteArray? = withContext(Dispatchers.IO) {
        if (albumId.isBlank()) null else localSongs.byAlbum[albumId]?.firstNotNullOfOrNull(disk::savedCover)
    }

    private suspend fun companions(song: SavedTrack) = withContext(Dispatchers.IO) {
        val id = song.track.artworkId
        val linked = id.isNotEmpty() && local.values.any {
            it != song && it.track.artworkId == id && disk.shareCover(it, song, android.system.Os::link)
        }
        if (!linked && id.isNotEmpty()) {
            try { session.cover(song.track, cache = false)?.let { ensureActive(); disk.saveCover(song, it) } }
            catch (e: CancellationException) { throw e }
            catch (e: SessionExpired) { throw e }
            catch (_: Exception) { /* Missing artwork does not invalidate the saved audio. */ }
        }
        ensureActive()
        try {
            val lines = session.lyrics(song.track, cache = false)
            ensureActive()
            if (lines.isNotEmpty()) disk.saveLyrics(song, lines)
        } catch (e: CancellationException) { throw e }
          catch (e: SessionExpired) { throw e }
          catch (_: Exception) { /* The track may have no lyrics. */ }
    }

    private suspend fun persist(value: DownloadIndex) {
        withContext(NonCancellable + Dispatchers.IO) { disk.saveIndex(value) }
        val previous = index?.policy
        index = value
        if (value.policy != previous && scope.isActive) schedule()
    }

    private fun runBatch(network: Boolean = true, action: suspend () -> String?) {
        if (!state.value.ready || state.value.busy || pending?.isActive == true || !scope.isActive) return
        ahead.stop()
        usesNetwork = network
        state.value = state.value.copy(busy = true, message = null)
        pending = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var message: String? = null
            var expired = false
            try {
                message = cache.storage.withLock { action() }
            } catch (e: CancellationException) {
                message = if (state.value.manual) "Paused. Resume from Downloads." else "Download cancelled."
                throw e
            }
              catch (_: SessionExpired) { expired = true }
              catch (_: DownloadDenied) { message = "Downloads aren’t allowed for this account." }
              catch (_: SmartLimit) { message = "Collection too large. Choose fewer songs." }
              catch (_: Exception) { message = "Couldn’t update downloads. Check storage, collections and connection." }
              finally {
                  importing = false
                  if (scope.isActive) withContext(NonCancellable) { refresh(message, expired) }
              }
        }
    }

    var lastManualFailures: Int? = null
        private set

    private enum class Transfer(val message: String?) {
        Done(null), Full("Automatic download limit reached."),
        Failed("Some songs couldn’t be saved. Check storage and connection, then retry.")
    }

    private suspend fun transfer(batch: List<Track>, budget: Long? = null): Transfer {
        var left = budget
        var failed = 0
        for ((position, track) in batch.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (left != null && left <= 0) return Transfer.Full
            state.value = state.value.copy(current = track, remaining = batch.size - position, progress = 0f)
            try {
                val saved = disk.download(session, track, left, index?.policy?.quality ?: StreamQuality()) { percent ->
                    state.value = state.value.copy(progress = percent)
                }
                if (left != null) left -= saved.bytes
                local = local + (track.id to saved)
                state.value = state.value.copy(songs = state.value.songs + saved)
                if (index?.policy?.completeDownloads != false) {
                    companions(saved)
                    prepareWaveform(saved)
                }
            } catch (e: CancellationException) { throw e }
              catch (e: SessionExpired) { throw e }
              catch (e: DownloadDenied) { throw e }
              catch (_: DownloadLimit) { return Transfer.Full }
              catch (_: Exception) {
                  failed++
                  if (budget == null) {
                      failures.record(track)
                      lastManualFailures = failed
                  }
                  if (failed >= 3) break
              }
        }
        return if (failed == 0) Transfer.Done else Transfer.Failed
    }

    fun refreshPlayed() = runBatch {
        val saved = local
        val times = mutableMapOf<String, Double>()
        val groups = withContext(Dispatchers.Default) { LibraryDetails.batches(saved.values.map { it.track }) }
        try {
            for ((i, group) in groups.withIndex()) {
                state.value = state.value.copy(message = "Checking recent plays · " + (i + 1) + " of " + groups.size)
                times.putAll(group.played(session))
            }
        } catch (_: HistoryUnavailable) {
            return@runBatch "DN didn’t return complete play history. Saved order unchanged."
        }
        val count = withContext(Dispatchers.IO) { ensureActive(); disk.savePlayed(saved, times) }
        if (count == 0) "No recent plays for these downloads." else "Saved recent plays for $count songs."
    }

    fun clearPlayed() = runBatch(network = false) {
        withContext(Dispatchers.IO) { disk.clearPlayed() }
        "Cleared recent plays on this device."
    }

    fun refreshDetails() = runBatch {
        val saved = local
        var checked = 0
        var matched = 0
        var changed = 0
        val groups = withContext(Dispatchers.Default) { LibraryDetails.batches(saved.values.map { it.track }) }
        for (group in groups) {
            state.value = state.value.copy(message = "Refreshing song details · $checked of " + saved.size)
            val updates = group.resolve(session)
            withContext(Dispatchers.IO) {
                for ((id, track) in updates) {
                    ensureActive()
                    val song = saved.getValue(id)
                    if (song.track == track) continue
                    disk.refreshDetails(song, track)
                    changed++
                }
            }
            matched += updates.size
            checked += group.tracks.size
        }
        "Song details updated for $changed of $checked." +
            if (checked > matched) " No exact match for " + (checked - matched) + "." else ""
    }

    fun refreshMarks() = runBatch {
        val before = edits.value
        val tracks = state.value.songs.map { it.track }
        val favorites = session.favoriteIDs()
        val ratings = session.ratings(tracks)
        currentCoroutineContext().ensureActive()
        update { it.refreshed(before, ratings, favorites) }
        "Favorites and ratings updated."
    }

    fun discardUnfinished() = runBatch(network = false) {
        withContext(Dispatchers.IO) { disk.discardManualQueue() }
        "Unfinished list cleared. Saved songs were kept."
    }

    private val earlierMedia by lazy { EarlierMedia(context) }
    val hasEarlierDownloads by lazy { File(directory, "dn-offline").isDirectory || earlierMedia.hasQueue }
    private var importing = false
    val hasEarlierSettings by lazy {
        hasEarlierDownloads || File(context.applicationInfo.dataDir, "shared_prefs").list()?.any { it.startsWith("dn.offline.") } == true
    }

    suspend fun earlierRules(filters: List<FilteredSection>): EarlierDownloadRules? {
        check(online && !offlineOnly && scope.isActive)
        val owner = session.earlierDownloadScope()
        return withContext(Dispatchers.IO) {
            val prefs = context.getSharedPreferences("dn.offline." + owner, android.content.Context.MODE_PRIVATE)
            EarlierDownloadRules.read(owner, prefs.all, filters)
        }
    }

    private val review = MutableStateFlow<EarlierDownloads?>(null)
    val earlierReview = review.asStateFlow()
    fun cancelReview() { review.value = null }

    fun checkEarlier(confirmed: EarlierDownloads? = null, includePending: Boolean = false) = runBatch {
        importing = true
        review.value = null
        val policy = index ?: return@runBatch "Check automatic download settings first."
        val owner = session.earlierDownloadScope()
        val excluded = local.keys + policy.excluded
        val paused = state.value.unfinished.mapTo(hashSetOf()) { it.id }
        val plan = withContext(Dispatchers.IO) {
            EarlierDownloads.inspect(directory, owner, excluded, policy.excludedDigests, paused, earlierMedia::pending) { name ->
                context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).all
            }
        }
        if (plan.count == 0 && plan.pending == 0 && plan.queueUnavailable)
            return@runBatch "Couldn’t read earlier unfinished downloads. The earlier queue is unchanged."
        if (plan.count == 0 && plan.pending == 0) return@runBatch if (plan.skipped == 0) "No earlier downloads to import for this listener."
            else "No new downloads. Couldn’t read " + plan.skipped + " earlier files."
        if (confirmed == null || !plan.matches(confirmed)) {
            review.value = plan
            return@runBatch if (confirmed == null) null else "Downloads changed. Review the new selection."
        }
        val copied = withContext(Dispatchers.IO) {
            earlierMedia.companions(owner).use { db ->
                plan.copyInto(disk, includePending, { earlierMedia.read(db, it) }) { track, remaining, fraction ->
                    state.value = state.value.copy(current = track, remaining = remaining, progress = fraction)
                }
            }
        }
        val summary = if (copied == 1) "Imported 1 download." else "Imported $copied downloads."
        if (includePending && plan.pending > 0) {
            val added = if (plan.pending == 1) "1 paused download" else "${plan.pending} paused downloads"
            val imported = if (copied > 0) "$summary " else ""
            "${imported}Added $added. Choose Resume in Downloads to start."
        } else "$summary Earlier copies were kept."
    }

    fun savePagedAlbum(album: Pin, loaded: List<Track>) = runBatch {
        if (offlineOnly) return@runBatch "Turn off offline mode to download."
        state.value = state.value.copy(message = "Checking all album tracks…")
        val songs = try { session.albumDownloadTracks(album, loaded) }
        catch (_: PlaylistChanged) { return@runBatch "This album changed. Reopen it before downloading." }
        currentCoroutineContext().ensureActive()
        state.value = state.value.copy(message = null)
        saveManual(songs)
    }

    fun save(tracks: List<Track>) = runBatch(network = tracks.any { it.id !in local }) { saveManual(tracks) }

    private suspend fun saveManual(tracks: List<Track>): String? {
        val requested = tracks.distinctBy { it.id }
        val batch = requested.filterNot { local.containsKey(it.id) }
        if (batch.isNotEmpty() && offlineOnly) return "Turn off offline mode to download."
        withContext(Dispatchers.IO) {
            for (track in requested) {
                ensureActive()
                local[track.id]?.takeIf { it.cached }?.let(disk::makeManual)
            }
        }
        if (batch.isEmpty()) return "Available offline."
        // Persist the request before the first network call. Older paused requests stay paused.
        val resumable = withContext(Dispatchers.IO) {
            runCatching { disk.manualQueue(local.keys, batch) }.isSuccess
        }
        state.value = state.value.copy(manual = resumable)
        currentCoroutineContext().ensureActive()
        failures.begin()
        lastManualFailures = 0
        val result = transfer(batch)
        index?.let { old ->
            val updated = old.allowing(local.keys)
            if (updated != old) persist(updated)
        }
        return if (result == Transfer.Failed && resumable) "Some songs couldn’t be saved. Resume from Downloads."
        else result.message
    }

    fun selectedCopies(owner: DroppedNeedle.Session, tracks: List<Track>): SavedCopyBatch? =
        if (owner === session) SavedCopyBatch.select(tracks, local) else null

    // One local batch, one inventory refresh. Calling keep/remove repeatedly would drop every
    // operation after the first while the download worker is busy.
    fun editCopies(batch: SavedCopyBatch, keep: Boolean): Boolean {
        if (!scope.isActive || !state.value.ready || state.value.busy || pending?.isActive == true ||
            !batch.current(local) || (if (keep) !batch.canKeep else index == null)) return false
        runBatch(network = false) {
            if (!batch.current(local)) return@runBatch "Downloads changed. Select the songs again."
            if (!keep) {
                val before = requireNotNull(index)
                persist(before.copy(excluded = before.excluded + batch.files.map { it.track.id }))
            }
            withContext(Dispatchers.IO) {
                for (song in batch.files) {
                    ensureActive()
                    if (!keep) disk.remove(song)
                    else if (song.cached || song.automatic) disk.makeManual(song)
                }
            }
            if (keep) "Saved as manual downloads." else "Removed from this device."
        }
        return true
    }

    fun keep(song: SavedTrack) = runBatch(network = false) {
        require(local[song.track.id] == song)
        withContext(Dispatchers.IO) { disk.makeManual(song) }
        "Saved as a manual download."
    }

    fun remove(song: SavedTrack) = runBatch(network = false) {
        require(local[song.track.id] == song)
        index?.let { persist(it.copy(excluded = it.excluded + song.track.id)) }
        withContext(Dispatchers.IO) { disk.remove(song) }
        null
    }

    fun syncIfDue(lists: List<DeviceList>, filters: List<FilteredSection>) {
        if (session.offlineOnly) return
        val old = index ?: return
        val now = System.currentTimeMillis()
        if (!old.due(now, pauseUntil)) return
        if (old.policy.sources.isEmpty() && state.value.songs.none { it.automatic }) return
        if (old.policy.sources.isNotEmpty() && !allowed(old.policy)) return
        update(lists, filters)
    }

    private fun allowed(policy: DownloadPolicy) = network.online && (!policy.unmetered || network.unmetered)

    // A cache change must not refresh collections or replace their current membership.
    fun changePlaybackCache(change: (DownloadPolicy) -> DownloadPolicy) = runBatch(network = false) {
        val original = requireNotNull(index)
        val next = change(original.policy)
        val policy = original.policy.copy(cachePlayback = next.cachePlayback, cacheMiB = next.cacheMiB,
            aheadWifi = next.aheadWifi, aheadCellular = next.aheadCellular)
        if (policy != original.policy) persistPolicy(original, original.copy(policy = policy))
        null
    }

    private suspend fun persistPolicy(original: DownloadIndex, old: DownloadIndex) {
        cache.invalidate()
        persist(old)
        if (old.policy.cacheBytes < original.policy.cacheBytes) {
            val keep = cache.protectedIDs()
            val songs = withContext(Dispatchers.IO) {
                disk.trimCache(old.policy.cacheBytes, keep)
                disk.scan()
            }
            local = songs.associateBy { it.track.id }
            state.value = state.value.copy(songs = songs)
        }
    }

    fun update(lists: List<DeviceList>, filters: List<FilteredSection>, next: DownloadPolicy? = null,
               earlier: EarlierDownloadRules? = null) = runBatch {
        val original = requireNotNull(index)
        val edited = next?.let { original.editing(it) } ?: original
        val old = if (earlier == null) edited else {
            if (next == null || earlierRules(filters) != earlier)
                return@runBatch "Earlier settings changed. Review them again before saving."
            earlier.applying(edited, local.keys)
        }
        currentCoroutineContext().ensureActive()
        if (next != null) persistPolicy(original, old)
        currentCoroutineContext().ensureActive()
        network.pauseDownloads(session.offlineScope, 0)
        pauseUntil = System.currentTimeMillis() + 300000L
        if (old.policy.sources.isNotEmpty() && !allowed(old.policy)) {
            return@runBatch if (old.policy.unmetered) "Waiting for an unmetered connection." else "Waiting for a connection."
        }
        coroutineScope {
            val sync = async {
                val plan = session.downloadPlan(old, lists, filters)
                ensureActive()
                val batch = plan.reconcile(state.value.songs, queued() + edits.value.outstanding.map { it.id })
                persist(plan.index)
                var available = batch.remaining
                for (song in batch.obsolete) {
                    ensureActive()
                    if (song.track.id in queued() || edits.value.outstanding.any { it.id == song.track.id }) {
                        available = (available - song.bytes).coerceAtLeast(0)
                        continue
                    }
                    withContext(Dispatchers.IO) { disk.removeAutomatic(song) }
                    local = local - song.track.id
                }
                withContext(Dispatchers.IO) {
                    for (song in batch.promotions) {
                        ensureActive()
                        disk.promoteCache(song)
                    }
                }
                val result = transfer(batch.missing, available)
                ensureActive()
                if (result != Transfer.Failed)
                    persist(plan.index.copy(refreshed = System.currentTimeMillis()))
                result.message ?: when {
                    plan.incomplete -> "Some sources are unavailable. Existing downloads were kept."
                    batch.limited -> Transfer.Full.message
                    old.policy.sources.isEmpty() -> "Automatic downloads off. Queued songs are kept until a later update."
                    else -> "Automatic downloads updated."
                }
            }
            val watch = launch {
                if (old.policy.sources.isNotEmpty()) while (isActive) {
                    delay(1000)
                    if (!allowed(old.policy)) { sync.cancel(); break }
                }
            }
            try { sync.await() } finally { watch.cancel() }
        }
    }

    internal fun networkPolicyChanged() {
        if (state.value.ready) schedule()
        if (session.offlineOnly) {
            ahead.stop()
            cache.invalidate()
            // Do not discard automatic rules or apply the six-hour manual cancellation delay.
            if (state.value.busy && usesNetwork) pending?.cancel()
        } else {
            retryAfter = 0L
            syncFeedback()
        }
    }

    fun cancel() {
        if (state.value.manual || importing) { pending?.cancel(); return }
        pauseUntil = System.currentTimeMillis() + DownloadIndex.REFRESH_INTERVAL
        network.pauseDownloads(session.offlineScope, pauseUntil)
        pending?.cancel()
    }

    internal fun close(forget: Boolean) {
        if (forget) {
            backgroundPolicy?.invoke(null)
            network.pauseDownloads(session.offlineScope, 0)
        }
        backgroundPolicy = null
        ahead.stop()
        cache.invalidate()
        val job = scope.coroutineContext.job
        job.cancel()
        if (forget) CoroutineScope(Dispatchers.IO).launch {
            job.join()
            runCatching { disk.clear() }
        }
    }
}
