package app.otohari.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import kotlinx.coroutines.android.asCoroutineDispatcher
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import app.otohari.core.Station
import app.otohari.core.StationVote
import app.otohari.core.UpcomingOrder
import app.otohari.core.upcomingPositions
import app.otohari.core.UpcomingEdit
import app.otohari.core.DroppedNeedle
import app.otohari.core.Track
import app.otohari.core.QueueSnapshot
import app.otohari.core.OfflineQueueReview
import app.otohari.core.QueueName
import app.otohari.core.AccountQueue
import app.otohari.core.JamPage
import app.otohari.core.JamHost
import app.otohari.core.JamCommand
import app.otohari.core.AccountQueueChanged
import app.otohari.core.recheckQueue
import app.otohari.core.canShareOnDN
import app.otohari.core.SavedQueues
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import app.otohari.core.Continuation
import app.otohari.core.GuestDJMode
import app.otohari.core.QueuePlacement
import app.otohari.core.QueueSuggestions
import kotlinx.coroutines.*
import okhttp3.OkHttpClient

/** One owner per signed-in session. Only local DN track IDs can become playback URLs. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LibraryPlayer(context: Context, internal val session: DroppedNeedle.Session,
                    internal val rememberQueue: Boolean, background: Boolean = false) {
    // Media3, Smart Fade and waveform reads use a separate transport from the API.
    internal val http = OkHttpClient.Builder().addNetworkInterceptor(app.otohari.core.ServerAddress.localRoute).followRedirects(false).followSslRedirects(false)
        .addInterceptor { chain ->
            session.requireStreaming()
            chain.proceed(chain.request())
        }.build()
    private val processor = PlaybackSound.GainProcessor()
    private val outputMonitor = OutputMonitor(::updateOutput)
    internal val playingSong = PlayingSong(context.applicationContext.cacheDir)
    private val bufferControl = MusicLoadControl(
        context.applicationContext.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice != false
    )
    internal val local = ExoPlayer.Builder(context.applicationContext,
        PlaybackSound.renderers(context.applicationContext, processor, outputMonitor))
        .setLoadControl(bufferControl)
        .setMediaSourceFactory(object : MediaSource.Factory by MediaSource.Factory.UNSUPPORTED {
            override fun getSupportedTypes() = intArrayOf(androidx.media3.common.C.CONTENT_TYPE_OTHER)
            override fun createMediaSource(mediaItem: MediaItem) = source(mediaItem)
        }).build().apply {
        setAudioAttributes(AudioAttributes.DEFAULT, true)
        setHandleAudioBecomingNoisy(true)
        if (background) setWakeMode(androidx.media3.common.C.WAKE_MODE_LOCAL)
    }
    val speakers = (context.applicationContext as? SpeakerHost)?.speakers(local, http, ::speakerMedia)
    internal val engine: Player = speakers?.player ?: local
    val player: Player get() = engine
    private val silentTrack: Boolean get() = speakers?.connected != true && !local.playWhenReady &&
        DecoderRecovery.missingAudio(local)
    val playbackFailed: Boolean get() = engine.playerError != null || silentTrack
    val lyricSpeed: Double get() = if (engine.isPlaying) engine.listeningSpeed.toDouble() else 0.0
    // Before prepare(), Media3 has a placeholder timeline. Seeking it changes the
    // resume offset without opening the stream. A live source decides for itself.
    private val savedLength: Long get() = current?.durationSeconds?.takeIf { it > 0 && it <= 604800 }
        ?.let { (it * 1000).toLong() }?.takeIf { it > 0 } ?: androidx.media3.common.C.TIME_UNSET
    private val awaitingPlay: Boolean get() = engine.playbackState == Player.STATE_IDLE &&
        !engine.playWhenReady && engine.playerError == null && speakers?.connected != true
    val duration: Long get() = when {
        speakers?.connected == true -> speakers.duration.takeIf { it > 0 } ?: savedLength
        awaitingPlay -> savedLength
        else -> engine.duration.takeIf { it > 0 } ?: savedLength
    }
    val seekable: Boolean get() = when {
        speakers?.connected == true -> player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) && duration > 0
        awaitingPlay -> savedLength > 0
        else -> player.isCurrentMediaItemSeekable
    }

    // Track swipes and D-pad navigation select a neighbor directly. The Previous
    // button can also restart a saved queue before Media3 has prepared its timeline.
    val canPageForward: Boolean get() = continuation != null && !session.offlineOnly
    val nextNeedsPage: Boolean get() = canPageForward && current != null &&
        player.currentMediaItemIndex == queue.lastIndex && preview.status.value == null

    // A command can be available at the end of Media3's window even with no local successor.
    val canAutoplayNext: Boolean get() = guest == null && !session.offlineOnly && !feed.active &&
        preferences.autoplay.value && continuation == null && engine.repeatMode == Player.REPEAT_MODE_OFF &&
        current != null && engine.currentMediaItemIndex == queue.lastIndex && preview.status.value == null
    val canRequestStationNext: Boolean get() = feed.active && guest == null && !session.offlineOnly &&
        engine.repeatMode == Player.REPEAT_MODE_OFF && current != null && engine.currentMediaItemIndex == queue.lastIndex &&
        queue.size < StationFeed.MAX_TRACKS && preview.status.value == null
    val nextNeedsRequest: Boolean get() = nextNeedsPage || canAutoplayNext || canRequestStationNext

    fun next() {
        if (hostControl(JamCommand.Next) || away || !scope.isActive || radio.waiting) return
        cancelPlayRequest()
        when {
            preview.status.value != null -> preview.skip(1)
            nextNeedsPage -> {
                // Repeated presses join the same refill, even when Repeat All
                // would otherwise return to the first song on this page.
                advanceOccurrence = occurrence.value
                refill(manual = true)
            }
            canRequestStationNext -> {
                // Stations and paged queues are mutually exclusive. Join an existing
                // station plan without turning repeated presses into multiple skips.
                advanceOccurrence = occurrence.value
                fillStation(retry = true)
            }
            canAutoplayNext -> startRadio(manual = true)
            else -> player.seekToNextMediaItem()
        }
    }

    fun previous() {
        if (hostControl(JamCommand.Previous)) return
        cancelPlayRequest()
        if (preview.status.value != null) {
            preview.skip(-1)
            return
        }
        if (current == null) return
        if (player.playerError == null && seekable &&
            (player.currentPosition > 3_000L || !player.hasPreviousMediaItem() || player.mediaItemCount == 1)) {
            seekCurrent(0L)
        } else {
            player.seekToPreviousMediaItem()
        }
    }

    fun seekPosition(target: Long) {
        val length = duration
        if (length > 0 && seekable) seekCurrent(target.coerceIn(0, length - 1))
    }

    private fun seekCurrent(position: Long) {
        // The phone's forwarding player rejects seek-in-item on an unprepared
        // timeline. An indexed seek can still set the saved occurrence's offset.
        if (awaitingPlay) player.seekTo(player.currentMediaItemIndex, position)
        else player.seekTo(position)
    }

    private val prepared = MutableStateFlow(false)
    val mediaPrepared = prepared.asStateFlow()

    private fun speakerMedia(item: MediaItem): SpeakerMedia? {
        val track = (item.localConfiguration?.tag as? AudioEntry)?.track ?: return null
        if (item.mediaId != track.id || session.offlineOnly) return null
        val original = session.stream(track)
        if (item.localConfiguration?.uri.toString() != original.url.toString()) return null
        val route = preferences.streamRoute()
        val quality = preferences.selected(route)
        return SpeakerMedia(session.stream(track, quality), original, quality, route?.wifi) { downloads?.playable(track.id) }
    }

    var queue = emptyList<Track>()
        internal set
    internal val order = MutableStateFlow(UpcomingOrder(0))
    val upcoming = order.asStateFlow()
    val current: Track? get() = queue.getOrNull(player.currentMediaItemIndex)

    // The display can include a local file without changing Media3 seek or stall decisions.
    val availablePosition: Long get() {
        if (engine.playbackState == Player.STATE_READY && speakers?.connected != true &&
            (engine.currentMediaItem?.localConfiguration?.tag as? AudioEntry)?.let {
                it.localFile || it.buffer?.complete == true
            } == true) {
            duration.takeIf { it > 0 }?.let { return it }
        }
        return engine.bufferedPosition
    }

    val streamInfo: StreamInfo? get() {
        if (engine.playbackState == Player.STATE_IDLE || engine.playerError != null) return null
        if (speakers?.connected == true) return speakers.streamInfo
        return (engine.currentMediaItem?.localConfiguration?.tag as? AudioEntry)?.signal
    }

    internal val skippedHistory = MutableStateFlow(0)
    val windowStart = skippedHistory.asStateFlow()
    private val paged = MutableStateFlow(false)
    val hasMoreSongs = paged.asStateFlow()
    // Zero for a complete queue, null while the server total is unknown.
    private val pendingCount = MutableStateFlow<Int?>(0)
    val remainingSongs = pendingCount.asStateFlow()
    internal var continuation: Continuation? = null
        set(value) {
            field = value
            pendingCount.value = if (value == null) 0 else value.extent?.remaining
            paged.value = value != null
        }
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // A UI request can outlive the TV activity's visible interval. Keep this
    // independent of queueID so leaving TV never breaks paging or queue editing.
    class PlayRequest internal constructor()
    private var pendingPlay: PlayRequest? = null
    internal var advanceOccurrence: Long? = null
    internal var away = false

    fun requestPlay(): PlayRequest = PlayRequest().also {
        if (!away && scope.isActive) {
            advanceOccurrence = null
            pendingPlay = it
        }
    }

    fun acceptPlay(request: PlayRequest): Boolean {
        if (pendingPlay !== request) return false
        pendingPlay = null
        return true
    }

    fun cancelPlayRequest() {
        pendingPlay = null
        advanceOccurrence = null
        // An already-paused manual skip won't receive a second pause event.
        if (radio.waiting && !engine.playWhenReady) stopRadio()
    }

    fun leaveTelevision() {
        away = true
        stopListeningAlong()
        cancelPlayRequest()
        preview.close()
        engine.pause()
    }

    fun enterTelevision() { away = false }

    // A preview tap queued before joining a Jam can arrive after the controls disappear.
    // Never tear down a host or listener session to audition a catalog clip.
    private fun beginPreview(): Boolean {
        if (guest != null || away || session.offlineOnly || !scope.isActive) return false
        guestDjJob?.cancel()
        cancelPlayRequest()
        return true
    }

    val preview = PreviewPlayer(context.applicationContext, session, scope, engine, ::beginPreview)
    internal val radio = QueueRadio(scope, session::autoplay)
    val radioStatus = radio.status
    internal var stationRetry: Job? = null
    internal val feed = StationFeed(scope) { station, songs -> station.next(session, songs) }
    val stationStatus = feed.status
    val sleep = PlayerSleep(engine, local, speakers, scope, ::smartAdvance, ::pauseForSleep) {
        canContinue() || pending?.isActive == true || feed.waiting
    }

    private fun pauseForSleep() {
        if (guest != null) pauseJam(true)
        // A paused queue won't deliver another playWhenReady change on expiry.
        cancelPlayRequest()
        preview.pause()
        engine.pause()
    }

    fun startStation(station: Station, tracks: List<Track>, index: Int = 0) = performStartStation(station, tracks, index)

    fun finishStation() {
        detachStation()
        checkpoint()
    }

    fun steer(vote: StationVote? = null) {
        if (feed.active && vote != null) advanceOccurrence = null
        fillStation(vote, retry = true)
    }

    enum class Refill { Loading, Retry }
    internal val refillState = MutableStateFlow<Refill?>(null)
    val queueRefill = refillState.asStateFlow()
    internal var pending: Job? = null
    var queueID = 0L
        internal set

    internal val directory = context.applicationContext.noBackupFilesDir
    val preferences = PlaybackPreferences(context.applicationContext)
    init {
        if (rememberQueue && session.viewedMedia == null) {
            val scope = session.offlineScope
            val limits = context.getSharedPreferences("viewed-media-v1", Context.MODE_PRIVATE)
            session.viewedMedia = app.otohari.core.ViewedMedia(
                java.io.File(context.cacheDir, "viewed-v1/$scope"),
                readLimit = { limits.getInt(scope + it.name, it.defaultMiB) },
                saveLimit = { kind, limit ->
                    val key = scope + kind.name
                    val edit = limits.edit()
                    if (limit == null) edit.remove(key) else edit.putInt(key, limit)
                    edit.apply()
                })
        }
        if (rememberQueue && background) preferences.restoreMode(session)
    }
    val downloads = if (rememberQueue && background) SavedMusic(context.applicationContext, session, preferences, http) {
        queue.mapTo(hashSetOf()) { it.id }
    } else null
    internal val occurrenceId = MutableStateFlow(0L)
    val occurrence = occurrenceId.asStateFlow()
    private val waveformCache = WaveformDiskCache(
        java.io.File(context.applicationContext.cacheDir, "waveforms-v2"),
        session.offlineScope,
    )
    private val waveformAudio = WaveformAudio(
        context.applicationContext.cacheDir, http, { downloads?.file(it) },
        { if (preferences.online) preferences.selected() else null }, { downloads?.waveform(it) },
        waveformCache, playingSong::scan, measurement = { id, file ->
            downloads?.let { saved -> saved.playable(id)?.takeIf { it.file == file }?.let(saved::beginMeasurement) }
        }, stream = session::stream,
    )
    internal val peaks = WaveformReader(waveformAudio::read)
    private val localWaveform = waveformAudio::readSaved
    internal var prefetchJob: Job? = null

    // The waveform can finish its first attempt before the download or
    // temporary playback file. Wait only while that song is still visible.
    fun hasLocalWaveformSource(id: String) = playingSong.scan(id)?.complete == true ||
        downloads?.status?.value?.songs?.any { it.track.id == id } == true

    suspend fun awaitLocalWaveformSource(id: String) {
        if (hasLocalWaveformSource(id)) return
        val saved = downloads?.status
        if (saved == null) playingSong.available.first { it == id }
        else kotlinx.coroutines.flow.combine(saved, playingSong.available) { state, ready ->
            ready == id || state.songs.any { it.track.id == id }
        }.first { it }
    }

    suspend fun serverWaveform(track: Track): List<Float> {
        if (!preferences.online || session.offlineOnly || current?.id != track.id) return emptyList()
        val token = occurrence.value
        val values = try { session.audioAnalysis(track.id).waveform }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return emptyList() }
        return if (token == occurrence.value && current?.id == track.id) values else emptyList()
    }

    suspend fun waveform(track: Track, savedOnly: Boolean = false,
                         report: ((WaveformProgress) -> Unit)? = null): List<Float> {
        if (current?.id != track.id || player.playbackState == Player.STATE_IDLE) return emptyList()
        prefetchJob?.cancel()
        prefetchJob = null
        val length = duration
        val key = track.waveformKey(length)
        if (current?.waveformKey(length) != key) return emptyList()
        val value = if (savedOnly) peaks.read(track, length, localWaveform, report)
            else peaks.read(track, length, report = report)
        if (current?.waveformKey(length) != key) return emptyList()
        if (value.isNotEmpty()) scheduleNextWaveformPrefetch()
        return value
    }

    private fun scheduleNextWaveformPrefetch() {
        fun following() = upcomingPositions(player.currentMediaItemIndex, queue.size, player.repeatMode,
            sleep.remainingTracks.value).firstOrNull()
        val nextIndex = following() ?: return
        val nextTrack = queue[nextIndex]
        val nextMs = nextTrack.durationSeconds?.takeIf { it > 0 && it <= 3600 }?.let { (it * 1000).toLong() } ?: return
        if (peaks.hasCached(nextTrack, nextMs)) return
        // Never stream another whole song for an unseen rail. Reuse the
        // upcoming-song cache or a download, including one still in flight.
        val files = downloads
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            val key = nextTrack.waveformKey(nextMs)
            fun stillNext() = following() == nextIndex && queue.getOrNull(nextIndex)?.waveformKey(nextMs) == key
            delay(1500)
            if (!stillNext()) return@launch
            val saved = files?.status?.value?.songs?.any { it.track.id == nextTrack.id } == true
            peaks.prefetch(nextTrack, nextMs, localWaveform)
            if (saved || files == null || peaks.hasCached(nextTrack, nextMs)) return@launch
            files.status.first { state -> state.songs.any { it.track.id == nextTrack.id } }
            if (stillNext()) peaks.prefetch(nextTrack, nextMs, localWaveform)
        }
    }

    private suspend fun readCover(song: Track) = downloads?.cover(song) ?: session.cover(song)

    private val queueCovers = QueueThumbnails<android.graphics.Bitmap>(scope)
    // A downloads-only review must never subscribe to a live artwork request.
    fun coverVersion(album: String): Long? = session.coverVersion(album)
    private fun thumbnailKey(album: String, local: Boolean) = when {
        album.isBlank() -> ""
        local -> "local:$album"
        else -> "online:" + (coverVersion(album)?.let { "v$it/" } ?: "") + album
    }

    suspend fun queueThumbnail(song: Track, cacheOnly: Boolean = false) = withContext(Dispatchers.Main.immediate) {
        val local = cacheOnly || session.offlineOnly
        queueCovers.get(thumbnailKey(song.artworkId, local)) {
            val bytes = downloads?.cover(song) ?: session.cover(song, cacheOnly = local)
            decodeArtwork(bytes, maxEdge = 160)
        }
    }

    suspend fun albumThumbnail(albumId: String, cacheOnly: Boolean = false) = withContext(Dispatchers.Main.immediate) {
        if (albumId.isBlank() || '/' in albumId) return@withContext null
        val local = cacheOnly || session.offlineOnly
        queueCovers.get(thumbnailKey(albumId, local)) {
            val bytes = downloads?.cover(albumId) ?: downloads?.cover("/art/album:$albumId") ?: if (local || session.offlineOnly)
                session.cachedArtwork(albumId, null, null) else session.cover(albumId)
            decodeArtwork(bytes, maxEdge = 160)
        }
    }

    // Share the queue's small LRU and its two decode slots. A local-only request must
    // never join a live network read for the same key.
    suspend fun collectionThumbnail(key: String, cacheOnly: Boolean, read: suspend (local: Boolean) -> ByteArray?) =
        withContext(Dispatchers.Main.immediate) {
            val local = cacheOnly || session.offlineOnly
            queueCovers.get(thumbnailKey("/collection/$key", local)) {
                decodeArtwork(read(local || session.offlineOnly), maxEdge = 160)
            }
        }

    private val artwork = PlaybackArtwork(scope, "${context.applicationContext.packageName}.car-art", { current?.artworkId }) { id ->
        current?.takeIf { it.artworkId == id }?.let { readCover(it) }
    }
    // The artwork loader rechecks the active Media3 item after I/O and decoding.
    // Keep both checks on the player thread, even for background callers.
    suspend fun currentArtwork(albumId: String) = withContext(Dispatchers.Main.immediate) {
        artwork.currentBitmap(albumId)
    }
    suspend fun nowPlayingArtwork(handle: String) = withContext(Dispatchers.Main.immediate) {
        artwork.currentBitmapForHandle(handle)
    }
    val bitmapLoader: androidx.media3.common.util.BitmapLoader get() = artwork

    val offlineHistory = downloads?.let { app.droppedneedle.mobile.OfflineListening(context.applicationContext, session) }
    private val usbState = MutableStateFlow(UsbDacState())
    val usbDacState = usbState.asStateFlow()

    internal val smart = SmartTransition(context.applicationContext, scope, local, session, http,
        preferences, downloads, { processor.frame }, { processor.settings }, ::updateJoins)
    val smartFadeStatus get() = smart.status
    val smartFadeSummary get() = smart.summary
    private var advancingSpeaker = false
    private fun smartAdvance() = smart.advancing || advancingSpeaker
    internal val reporter = ListenReporter(engine, session, offlineHistory, ::smartAdvance, { duration }) { current }
    val historyRevision get() = reporter.historyRevision
    private val sound = SoundController(scope, session::loudness) { processor.frame = it }

    init {
        preview.volume = preferences.volume.value / 100f
        speakers?.onAdvance = { repeatSame ->
            reporter.finish(ended = true)
            // RoutedPlayer moves its local mirror with seekTo. Repeating the identical
            // occurrence doesn't move that mirror or emit a MediaItem transition.
            if (repeatSame) {
                sleep.repeatedOnSpeaker()
                occurrenceId.value++
            } else advancingSpeaker = true
        }
    }

    fun setVolume(percent: Int, generation: Int? = speakers?.state?.value?.generation) {
        if (generation != speakers?.state?.value?.generation) return
        if (speakers?.connected == true) {
            if (percent in 0..100 && engine.isCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS))
                engine.setDeviceVolume(percent, 0)
            return
        }
        if (percent !in 0..100 || percent == preferences.volume.value) return
        preferences.updateVolume(percent)
        smart.updateVolume()
        preview.volume = percent / 100f
    }

    fun setSmartFade(ms: Int) {
        smart.cancel(clearCache = ms <= 0)
        preferences.setSmartFade(ms)
        refreshSound()
        updateJoins()
    }

    fun setFades(id: String?, value: app.otohari.core.TrackFades?) {
        smart.cancel()
        preferences.setFades(id, value)
        processor.fades = preferences.fades.value
        updateJoins()
    }

    private fun updateOutput(device: AudioOutput) {
        val previous = preferences.equalizer.value
        preferences.output(device)
        // The two AudioTracks can switch routes at different times, even
        // when both outputs use the same calibration. Keep only the primary.
        if (previous.output?.key != device.key &&
            (previous.output != null || preferences.equalizer.value.headphone != null ||
                preferences.equalizer.value.effective != previous.effective)) applySound()
    }

    fun setHeadphoneEQ(device: AudioOutput, value: app.otohari.core.HeadphoneEQ?): Boolean {
        outputMonitor.refresh()
        if (!preferences.setCorrection(device, value)) return false
        applySound()
        return true
    }

    fun setParametric(profile: app.otohari.core.ParametricEQ?, enabled: Boolean) {
        preferences.profile(profile, enabled)
        applySound()
    }

    fun setMusicPreset(name: String?) {
        preferences.music(name)
        applySound()
    }

    fun setMeasureMissing(enabled: Boolean) {
        preferences.measureMissing(enabled)
        if (!enabled) downloads?.localGain?.clear()
    }

    fun setReplayGain(mode: app.otohari.core.ReplayGain) {
        preferences.replay(mode)
        applySound()
    }

    fun saveOutput(row: OutputProfile) {
        outputMonitor.refresh()
        val before = preferences.effectiveSound()
        preferences.saveOutput(row)
        if (preferences.effectiveSound() != before) applySound()
    }

    fun setOutputProfile(key: String, assign: Boolean) {
        outputMonitor.refresh()
        preferences.assign(key, assign)
        applySound()
    }

    fun setOutputCurve(expected: Equalization, settings: app.otohari.core.SoundSettings) {
        outputMonitor.refresh()
        preferences.edit(expected, settings)
        applySound()
    }

    fun setDspConfig(config: AudioDspConfig) {
        val clean = config.sanitized
        val previous = preferences.dsp.value
        preferences.setDsp(clean)
        processor.usbExclusiveMode = clean.usbExclusiveMode
        if (previous.usbExclusiveMode != clean.usbExclusiveMode) {
            refreshUsbDacState()
        }
        applySound()
    }

    private fun refreshUsbDacState() {
        if (!scope.isActive) return
        val manager = application.getSystemService(AudioManager::class.java)
        val usb = PrecisionAudioSink.findUsbDevice(manager)
        val exclusive = preferences.dsp.value.usbExclusiveMode
        if (usb == null) {
            usbState.value = UsbDacState(
                exclusiveRequested = exclusive,
                fallbackReason = if (exclusive) "No USB DAC connected" else null
            )
            return
        }
        val name = usb.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "USB Audio DAC"
        val accepted = processor.usbOutput.value
        val alteredSpeed = local.playbackParameters != androidx.media3.common.PlaybackParameters.DEFAULT
        // Detection alone cannot confirm the handoff. Wait for a matching renderer snapshot.
        val sameDevice = accepted.connected && accepted.deviceName == name
        usbState.value = accepted.copy(
            connected = true,
            deviceName = name,
            exclusiveRequested = exclusive,
            bitPerfectActive = exclusive && sameDevice && !alteredSpeed && accepted.bitPerfectActive,
            fallbackReason = when {
                !exclusive -> null
                alteredSpeed -> "Playback speed must be 1.0× for bit-perfect mode"
                sameDevice -> accepted.fallbackReason
                else -> null
            }
        )
    }

    private fun applySound() {
        smart.cancel()
        refreshSound(tagsChanged = true)
        updateJoins()
    }

    // Publish both sides before Media3 decodes the next period. The same file can be queued twice.
    internal fun updateJoins() {
        if (speakers?.connected == true) {
            smart.cancel()
            processor.joins = AlbumJoins()
            return
        }
        val from = engine.currentMediaItem?.localConfiguration?.tag as? AudioEntry
        val to = engine.nextMediaItemIndex.takeIf {
            from != null && it == engine.currentMediaItemIndex + 1 && sleep.remainingTracks.value != 1 &&
                engine.repeatMode != Player.REPEAT_MODE_ONE
        }?.let { engine.getMediaItemAt(it).localConfiguration?.tag as? AudioEntry }
        val shuffled = order.value.shuffled || engine.shuffleModeEnabled
        val album = processor.joins.prepare(from, to, shuffled)
        processor.joins = if (smart.reconcile(from, to, album)) album.prepare(from, to, shuffled, smart = true) else album
    }

    internal fun refreshSound(transition: Boolean = false, tagsChanged: Boolean = false) {
        val options = preferences.effectiveSound()
        val tags = if (tagsChanged && options.gain != app.otohari.core.ReplayGain.Off)
            PlaybackSound.embedded(engine.currentTracks) else null
        sound.update(current, queue.getOrNull(engine.nextMediaItemIndex), options, tags, transition,
            engine.playbackState != Player.STATE_IDLE && preferences.online && speakers?.connected != true,
            smart = preferences.smartFade.value > 0)
    }

    internal var cache: QueueCache? = null
    internal val saved = MutableStateFlow<SavedQueues?>(null)
    val savedQueues = saved.asStateFlow()
    internal val name = MutableStateFlow<QueueName?>(null)
    val queueName = name.asStateFlow()

    internal data class Previous(val state: QueueSnapshot, val label: QueueName?, val playing: Boolean)
    internal val previous = MutableStateFlow<Previous?>(null)
    val previousTitle = previous.map { it?.let { p ->
        (if (p.playing) "Resume · " else "Paused · ") + (p.label?.name ?: p.state.tracks[p.state.index].title)
    } }

    // The live Jam borrows the normal engine and listen reporter. The personal queue
    // and its undo slot remain the only recovery data on disk.
    internal class Guest(val personal: Previous?, val undo: Previous?, val repeat: Int, val host: JamHost?) {
        var command: JamCommand = JamCommand.Check
        var job: Job? = null
        var song: Long? = null
        var driving = false
        var syncAgain = false
        var pausingForSync = false
        val updates = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        var live = false
    }
    internal var guest: Guest? = null
    internal val following = MutableStateFlow<JamPage?>(null)
    val listeningAlong = following.asStateFlow()
    internal val held = MutableStateFlow(false)
    val jamPaused = held.asStateFlow()

    fun listenAlong(page: JamPage, hosting: Boolean = false): Boolean = performListenAlong(page, hosting)
    fun playJamSong(jam: String, from: Long, song: Long) = performPlayJamSong(jam, from, song)
    fun pauseJam(pause: Boolean) = performPauseJam(pause)
    fun stopListeningAlong() = performStopListeningAlong()
    fun restorePrevious() = performRestorePrevious()

    // Only an explicit local save may take a partial queue. Account saves require the complete selection.
    fun snapshot(): QueueSnapshot? = if (continuation == null && skippedHistory.value == 0) loadedSnapshot() else null

    fun loadedSnapshot(): QueueSnapshot? = capture()?.loadedCopy()?.let(::forStorage)

    fun reviewOfflineQueue(): OfflineQueueReview? = performReviewOfflineQueue()
    fun keepDownloads(review: OfflineQueueReview): Boolean = performKeepDownloads(review)

    // A linked player controls only the foreground listener's own local queue.
    // Preview, Jam, external receivers and a pending local play request take precedence.
    val handoffReady: Boolean get() = scope.isActive && !away && !replacing && !session.offlineOnly &&
        queueRestore?.isActive != true && pendingPlay == null && guest == null && !radio.waiting &&
        speakers?.connected != true && preview.status.value == null

    val handoffPlaying: Boolean get() = handoffReady && current != null && engine.playWhenReady &&
        engine.playbackState != Player.STATE_ENDED && engine.playerError == null &&
        engine.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

    fun handoffSnapshot(): QueueSnapshot? = performHandoffSnapshot()
    fun receiveHandoff(transfer: app.otohari.core.HandoffQueue) = performReceiveHandoff(transfer)

    fun unavailableJamQueueHint() = app.otohari.core.jamQueueHint(
        songs = queue.size, radio = feed.active || radio.waiting,
        partial = continuation != null || skippedHistory.value != 0
    )

    fun accountSnapshot() = snapshot()?.takeIf { guest == null && !feed.active && !radio.waiting && it.canShareOnDN }

    // Permission lasts only for the queue the listener explicitly saved or loaded.
    internal val sharing = MutableStateFlow<AccountQueue?>(null)
    val sharedQueue = sharing.asStateFlow()
    internal val conflict = MutableStateFlow(false)
    val sharingStopped = conflict.asStateFlow()
    internal var pauseSave: Job? = null

    fun shareOnPause(remote: AccountQueue? = null) {
        pauseSave?.cancel()
        pauseSave = null
        conflict.value = false
        sharing.value = remote
    }

    suspend fun resumeAccountQueue(before: AccountQueue) = loadCheckedQueue {
        session.recheckQueue(before).snapshot ?: throw AccountQueueChanged()
    }

    fun nameIfCurrent(value: QueueName, source: List<Track>) {
        if (source === queue) { name.value = value; checkpoint() }
    }

    fun updateName(old: QueueName, updated: QueueName?) {
        previous.value?.takeIf { it.label?.id == old.id }?.let {
            previous.value = it.copy(label = updated, state = it.state.copy(savedID = updated?.id))
            checkpoint()
        }
        if (name.value?.id == old.id) { name.value = updated; checkpoint() }
    }

    fun load(value: QueueName, state: QueueSnapshot) {
        replace(state, value, false)
    }

    internal var queueRestore: Job? = null
    suspend fun awaitQueueRestore() { queueRestore?.join() }

    fun connectQueue(owner: String) {
        preferences.connect(owner)
        refreshSound()
        processor.fades = preferences.fades.value
        performConnectQueue(owner)
    }

    internal var replacing = false

    fun checkpoint() {
        val store = cache ?: return
        if (replacing || guest != null) return
        store.save(forStorage(capture() ?: return), previous.value?.state)
    }

    /** Switching to downloads closes both decks and rebinds the same queue paused.
     * Keep the offset, cursor, shuffle order, station and previous queue for reconnect. */
    fun setOfflineOnly(enabled: Boolean) = performSetOfflineOnly(enabled)

    fun forgetQueue() = performForgetQueue()

    internal val guestDjPrefs = context.applicationContext.getSharedPreferences("guest-dj-v1", Context.MODE_PRIVATE)
    internal val guestDjState = MutableStateFlow(
        GuestDJMode.restore(guestDjPrefs.getString("${session.offlineScope}.guestDJ", null))
    )
    val guestDJ: kotlinx.coroutines.flow.StateFlow<GuestDJMode> = guestDjState.asStateFlow()
    internal var guestDjJob: Job? = null
    internal var guestDjAnchor: String? = null
    internal val guestDjSound = MutableStateFlow<Boolean?>(null)
    internal var guestDjCheckedAt = 0L
    val soundMixesAvailable = guestDjSound.asStateFlow()
    val scoutAvailable get() = session.libraryAccess?.restricted == false
    suspend fun checkSoundMixes() = loadGuestDJAvailability()
    internal val guestDjRecentIds = ArrayDeque<String>()
    internal val guestDjInjectedIds = LinkedHashSet<String>()
    internal var guestDjStreak = 0

    fun setGuestDJ(mode: GuestDJMode) = performSetGuestDJ(mode)

    fun setAutoplay(enabled: Boolean) {
        preferences.setAutoplay(enabled)
        if (!enabled) stopRadio()
    }

    // A delayed tap must never act like Next on a replacement queue.
    fun retryAutoplay(origin: Long, token: Long) {
        if (origin != queueID || token != occurrence.value || away || !scope.isActive ||
            radioStatus.value?.canRetry != true || !canAutoplayNext) return
        startRadio(manual = engine.playbackState != Player.STATE_ENDED)
    }

    fun setSpeed(value: Float) {
        if (value in preferences.speeds && local.playbackParameters.speed != value) {
            local.setPlaybackSpeed(value)
            refreshUsbDacState()
        }
    }

    private fun followQueue() {
        val store = downloads ?: return
        val playing = engine.isPlaying && speakers?.connected != true
        val ready = playing && !playingSong.deferUpcoming(duration - engine.currentPosition)
        store.followQueue(if (ready) queue else emptyList(), engine.currentMediaItemIndex,
            engine.repeatMode == Player.REPEAT_MODE_ONE, engine.repeatMode == Player.REPEAT_MODE_ALL,
            sleep.remainingTracks.value)
    }

    private val application = context.applicationContext
    private val reconnect = MutableStateFlow(false)
    val reconnecting = reconnect.asStateFlow()
    private var recoveryJob: Job? = null

    private fun cancelRecovery() {
        recoveryJob?.cancel()
        recoveryJob = null
        reconnect.value = false
    }

    private fun recoverDecoder() {
        if (!scope.isActive || away || guest != null || replacing || speakers?.connected == true ||
            preview.status.value != null || !DecoderRecovery.needed(local)) return
        val entry = local.currentMediaItem?.localConfiguration?.tag as? AudioEntry ?: return
        if (entry.compatibility != null || entry.converted || session.offlineOnly || preferences.streamRoute() == null) {
            if (local.playerError == null) local.pause()
            return
        }
        entry.compatibility = DecoderRecovery.choose(local, entry)
        entry.signal = null
        // An unsupported track may reach READY without an audio renderer. In that
        // case its clock is silent. Start the alternate stream at the beginning.
        if (local.playerError == null) {
            local.stop()
            local.seekTo(0)
        }
        // Keep the current occurrence and media position. Replacing the queue
        // would split one listen into two and lose the user's upcoming edits.
        local.prepare()
    }

    private fun recoverStream() {
        val error = local.playerError ?: return
        val entry = local.currentMediaItem?.localConfiguration?.tag as? AudioEntry ?: return
        fun eligible() = scope.isActive && !away && guest == null && !replacing && speakers?.connected != true &&
            !session.offlineOnly && preview.status.value == null && local.playWhenReady &&
            local.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            local.playbackState == Player.STATE_IDLE && local.playerError === error &&
            local.currentMediaItem?.localConfiguration?.tag === entry
        if (!eligible() || !StreamRecovery.transportError(error.errorCode, error.cause)) return
        val recovery = entry.recovery
        if (!recovery.begin(local.currentPosition, android.os.SystemClock.elapsedRealtime())) return
        val watch = StreamRecovery.Watch(recovery.openedOn)
        // Keep manual Retry available on the unchanged path. A real outage
        // or an already-replaced route also exposes Pause during the wait.
        reconnect.value = watch.changed(preferences.streamRoute())
        // Only poll while a transport failure is awaiting a replacement network.
        // The job belongs to this exact item and error, even for repeated songs.
        recoveryJob = scope.launch {
            while (true) {
                delay(1000)
                if (!eligible() || !recovery.withinDeadline(android.os.SystemClock.elapsedRealtime())) break
                val route = preferences.streamRoute()
                reconnect.value = watch.changed(route)
                if (!reconnect.value || route == null) continue
                recovery.attempted(local.currentPosition)
                reconnect.value = false
                local.prepare()
                return@launch
            }
            reconnect.value = false
        }
    }

    // Media3 pauses prepared audio, but a preview or reconnect may still be waiting.
    private val routeLoss = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            if (guest != null) pauseJam(true)
            if (speakers?.connected != true) {
                cancelPlayRequest()
                if (recoveryJob?.isActive == true) local.pause()
            }
            preview.pause()
        }
    }

    private val usbDeviceCallback = object : AudioDeviceCallback() {
        private fun changed() {
            processor.usbRouteRevision++
            refreshUsbDacState()
        }
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = changed()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = changed()
    }

    init {
        processor.usbExclusiveMode = preferences.dsp.value.usbExclusiveMode
        val playerHandler = Handler(local.applicationLooper)
        scope.launch(playerHandler.asCoroutineDispatcher()) {
            processor.usbOutput.collect { refreshUsbDacState() }
        }
        application.getSystemService(AudioManager::class.java)?.registerAudioDeviceCallback(usbDeviceCallback, playerHandler)
        refreshUsbDacState()
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) application.registerReceiver(routeLoss, filter, Context.RECEIVER_NOT_EXPORTED)
        else application.registerReceiver(routeLoss, filter)
        local.setPlaybackSpeed(preferences.speed.value)
        local.addListener(object : Player.Listener {
            private var watch: Job? = null
            override fun onEvents(player: Player, events: Player.Events) {
                if (!events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_POSITION_DISCONTINUITY)) return
                watch?.cancel()
                bufferControl.extend = false
                val entry = player.currentMediaItem?.localConfiguration?.tag as? AudioEntry
                playingSong.select(entry)
                if (!player.isPlaying || entry == null || entry.localFile) return
                // Keep connectivity queries off the Media3 loading thread. A route
                // change can make a running stream metered without a new item.
                watch = scope.launch {
                    while (isActive && player.isPlaying && !entry.localFile) {
                        bufferControl.extend = !session.offlineOnly && preferences.canBufferCurrentSong()
                        playingSong.update(scope, entry, bufferControl.extend)
                        delay(1000)
                    }
                    bufferControl.extend = false
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                preferences.updateSpeed(playbackParameters.speed)
            }
        })
        scope.launch {
            while (isActive) {
                delay(30000)
                if (engine.isPlaying) checkpoint()
            }
        }
        scope.launch { sleep.remainingTracks.collect { updateJoins(); followQueue() } }
        if (downloads != null) scope.launch {
            // Re-evaluate connectivity and saved policies even with no Media3 events.
            downloads.status.map { it.index?.policy?.readsAhead == true }.distinctUntilChanged().collectLatest { enabled ->
                if (!enabled) followQueue()
                else while (isActive) {
                    if (engine.isPlaying) followQueue()
                    delay(1000)
                }
            }
        }
        engine.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                advancingSpeaker = false
                prefetchJob?.cancel()
                peaks.cancel()
                occurrenceId.value++
                order.value = order.value.consumed(engine.currentMediaItemIndex)
                processor.joins = processor.joins.arrive(mediaItem?.localConfiguration?.tag as? AudioEntry,
                    smart.advancing || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                if (!replacing && guest == null) {
                    shapeQueueForCurrentTrack()
                }
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && !smart.isAdvance(
                        oldPosition.mediaItem?.localConfiguration?.tag, newPosition.mediaItem?.localConfiguration?.tag)) {
                    if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) guestDjJob?.cancel()
                    if (!replacing) hostControl(JamCommand.ReportSeek)
                    cancelPlayRequest()
                    smart.cancel()
                    processor.joins = processor.joins.restarted()
                    // Skipping a failed source changes the index but leaves Media3 idle
                    // with the old error. Prepare only on an intentional move to another song.
                    if (!replacing && oldPosition.mediaItemIndex != newPosition.mediaItemIndex &&
                        engine.playbackState == Player.STATE_IDLE && engine.playerError != null &&
                        engine.playWhenReady && speakers?.connected != true) engine.prepare()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                val visit = guest
                if (visit != null && !visit.driving && !replacing) {
                    // A headset or system Play can bypass resume(). Do not play the old
                    // item while waiting to find out whether the host is still paused.
                    if (playWhenReady) {
                        visit.pausingForSync = true
                        engine.pause()
                        pauseJam(false)
                    } else if (visit.pausingForSync) visit.pausingForSync = false
                    else {
                        held.value = true
                        if (visit.host != null) visit.updates.trySend(Unit)
                    }
                }
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST &&
                    preview.status.value == null) sharePausedPosition()
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) interruptPendingAudio()
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                // Transient focus loss keeps playWhenReady true. Resume the current
                // song on focus gain, never a request started before the interruption.
                if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                    if (guest != null) pauseJam(true)
                    interruptPendingAudio()
                }
            }

            private fun interruptPendingAudio() {
                cancelPlayRequest()
                if (preview.status.value?.loading == true) preview.close()
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) smart.finishAdvance()
                if (events.containsAny(Player.EVENT_PLAYER_ERROR, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_DEVICE_INFO_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) {
                    cancelRecovery()
                    if (events.contains(Player.EVENT_PLAYER_ERROR) && player.playerError != null) recoverStream()
                }
                if (events.containsAny(Player.EVENT_PLAYER_ERROR, Player.EVENT_TRACKS_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) recoverDecoder()
                if (player.isPlaying && events.contains(Player.EVENT_IS_PLAYING_CHANGED))
                    (player.currentMediaItem?.localConfiguration?.tag as? AudioEntry)?.recovery?.ready()
                prepared.value = player.playbackState != Player.STATE_IDLE
                if (downloads != null) {
                    followQueue()
                    if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                        downloads.observePlayback(null, null, false)
                    } else {
                        val entry = player.currentMediaItem?.localConfiguration?.tag as? AudioEntry
                        val next = player.nextMediaItemIndex.takeIf { it in 0 until player.mediaItemCount }
                            ?.let { player.getMediaItemAt(it).localConfiguration?.tag as? AudioEntry }
                        downloads.observePlayback(entry, next, player.isPlaying && speakers?.connected != true)
                    }
                }
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && player.isPlaying) outputMonitor.refresh()
                if (events.contains(Player.EVENT_DEVICE_INFO_CHANGED)) {
                    advancingSpeaker = false
                    updateJoins()
                }
                if (events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) smart.cancel()
                if (events.containsAny(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYER_ERROR,
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED)) updateJoins()
                if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                    cancelPlayRequest()
                    if (player.playWhenReady) preview.close()
                }
                if (events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED) ||
                    events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) && !player.playWhenReady) stopRadio()
                if (player.repeatMode != Player.REPEAT_MODE_OFF && feed.active) detachStation()
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED) && player.isPlaying) fillStation()
                if (guest?.song != null && !replacing && events.contains(Player.EVENT_REPEAT_MODE_CHANGED) &&
                    player.repeatMode != Player.REPEAT_MODE_OFF) player.repeatMode = Player.REPEAT_MODE_OFF
                if (guest?.host != null && !replacing && guest?.driving == false) {
                    if (events.contains(Player.EVENT_PLAYER_ERROR) && player.playerError != null) pauseJam(true)
                    if (events.containsAny(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_DEVICE_INFO_CHANGED) ||
                        (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED))
                        guest?.updates?.trySend(Unit)
                }
                if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED)
                    startRadio()
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TRACKS_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                    val transition = events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)
                    refreshSound(transition, transition || events.contains(Player.EVENT_TRACKS_CHANGED))
                }
                if (events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED)) checkpoint()
                if (player.playWhenReady && events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED)) refill()
            }
        })
    }

    internal fun items(tracks: List<Track>) = tracks.map { track ->
        val request = session.stream(track)
        val metadata = MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist)
            .setAlbumTitle(track.album).setArtworkUri(artwork.address(track.artworkId))
            .setDurationMs(track.durationSeconds?.takeIf { it > 0 && it <= 604800 }?.let { (it * 1000).toLong() })
            .build()
        MediaItem.Builder().setMediaId(track.id).setMediaMetadata(metadata)
            .setTag(AudioEntry(track)).setUri(request.url.toString()).build()
    }

    // A single factory keeps seek and offline support when replacing only the
    // upcoming media items. Never treat a controller-supplied URI as a source.
    private fun source(item: MediaItem): MediaSource {
        val entry = item.localConfiguration?.tag as? AudioEntry ?: error("Missing library track")
        val track = entry.track
        require(item.mediaId == track.id && item.localConfiguration?.uri.toString() == session.stream(track).url.toString())
        val duration = track.durationSeconds?.let { (it * 1_000_000).toLong() } ?: androidx.media3.common.C.TIME_UNSET
        val timeline = ConversionSource.Timeline(duration)
        return ConversionSource.create(item, entry, timeline) {
            AudioSource(http, session, entry, downloads, timeline, playingSong) {
                val route = preferences.streamRoute()
                entry.recovery.openedOn = route
                preferences.selected(route)
            }
        }
    }

    fun playShuffled(tracks: List<Track>, next: Continuation? = null, server: Boolean = false) =
        performPlayShuffled(tracks, next, server)

    fun toggleShuffle() = performToggleShuffle()

    fun loadMoreSongs(origin: Long) {
        if (origin == queueID && refillState.value == null) refill(manual = true)
    }

    fun retryRefill() {
        if (refillState.value == Refill.Retry) refill(manual = true)
    }

    fun play(tracks: List<Track>, index: Int, next: Continuation? = null) {
        replace(QueueSnapshot(tracks, index, 0, guest?.repeat ?: engine.repeatMode, next), null, true)
        if (guest == null && guestDjState.value.active) {
            shapeQueueForCurrentTrack()
        }
    }

    /** Media3 issues prepare/play after committing a validated car selection. */
    fun prepareCarSelection(choice: app.otohari.core.QuickSelection, offsetMs: Long) {
        val mode = if (choice.station == null) engine.repeatMode else Player.REPEAT_MODE_OFF
        replace(QueueSnapshot(choice.tracks, choice.index, offsetMs.coerceIn(0L, 86_400_000L), mode, choice.next),
            null, false)
        choice.station?.let {
            feed.attach(it)
            checkpoint()
        }
        refill()
    }

    /** Capture once when a menu opens. enqueueQuick rechecks the live state at selection. */
    val manualQueueID: Long?
        get() = queueID.takeIf { current != null && guest == null && !feed.active && !radio.waiting }

    /** Manual picks may repeat a song. Never replace a queue or disconnect a station. */
    fun enqueueQuick(origin: Long, song: Track, placement: QueuePlacement) =
        enqueueQuick(origin, listOf(song), placement)

    fun enqueueQuick(origin: Long, tracks: List<Track>, placement: QueuePlacement): Boolean =
        performEnqueueQuick(origin, tracks, placement)

    /** Never start a new queue or detach a running station from a stale suggestions screen. */
    fun enqueueSuggestion(origin: Long, song: Track): Boolean {
        if (QueueSuggestions(listOf(song)).available(queue).isEmpty()) return false
        return enqueueQuick(origin, song, QueuePlacement.UpNext)
    }

    fun enqueue(tracks: List<Track>, placement: QueuePlacement) = performEnqueue(tracks, placement)

    fun moveUpcoming(from: Int, to: Int, prioritize: Boolean = false) {
        val target = UpcomingEdit.open(from, engine.currentMediaItemIndex, occurrence.value, queue, order.value) ?: return
        editQueue(target, to, prioritize)
    }

    /** Keep the actual Media3 item when only its position changes, even across duplicate IDs. */
    fun editQueue(target: UpcomingEdit, to: Int?, prioritize: Boolean = false): Boolean =
        performEditQueue(target, to, prioritize)

    fun jump(index: Int) {
        if (index !in queue.indices) return
        cancelPlayRequest()
        engine.seekToDefaultPosition(index)
        resume()
    }

    fun resume() {
        if (guest != null) { pauseJam(false); return }
        cancelPlayRequest()
        if (current == null || radio.waiting) return
        if (silentTrack) {
            // An explicit retry may have a new connection or a usable download.
            (local.currentMediaItem?.localConfiguration?.tag as? AudioEntry)?.compatibility = null
            local.stop()
            local.seekTo(0)
        }
        if (engine.playbackState == Player.STATE_ENDED) engine.seekToDefaultPosition()
        if (engine.playbackState == Player.STATE_IDLE) engine.prepare()
        engine.play()
    }

    fun toggle() {
        val finding = radio.waiting
        cancelPlayRequest()
        if (finding) {
            stopRadio()
            engine.pause()
        } else if (engine.playWhenReady && engine.playbackState != Player.STATE_ENDED && (engine.playerError == null || reconnect.value)) {
            engine.pause()
        } else resume()
    }

    /** Called only by the visible player. The meter taps decoded PCM before device volume. */
    fun visualSample(bands: Boolean): DoubleArray? = if (engine.isPlaying && speakers?.connected != true) processor.levels.read(bands) else null
    fun stereoSample(): DoubleArray? = if (engine.isPlaying && speakers?.connected != true) processor.levels.stereo() else null
    fun stopVisuals() = processor.levels.stop()

    fun release() {
        stopListeningAlong()
        shareOnPause()
        cancelRecovery()
        application.unregisterReceiver(routeLoss)
        application.getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(usbDeviceCallback)
        cancelPlayRequest()
        guestDjJob?.cancel()
        guestDjJob = null
        guestDjInjectedIds.clear()
        guestDjRecentIds.clear()
        prefetchJob?.cancel()
        peaks.close()
        stopVisuals()
        outputMonitor.close()
        smart.cancel()
        preview.close()
        checkpoint()
        cache = null
        detachStation()
        downloads?.close(forget = false)
        cancelRefill()
        scope.cancel()
        reporter.close()
        offlineHistory?.close(forget = false)
        speakers?.close()
        engine.release()
        previous.value = null
        skippedHistory.value = 0
        queue = emptyList()
        order.value = UpcomingOrder(0)
    }
}
