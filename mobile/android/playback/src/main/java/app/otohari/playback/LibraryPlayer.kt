package app.otohari.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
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
import app.otohari.core.canHostHere
import app.otohari.core.JamMove
import app.otohari.core.JamFollow
import app.otohari.core.jams
import app.otohari.core.jamEvents
import kotlinx.coroutines.channels.Channel
import app.otohari.core.canListenAlong
import app.otohari.core.Codec
import app.otohari.core.AccountQueueChanged
import app.otohari.core.recheckQueue
import app.otohari.core.saveAccountQueue
import app.otohari.core.canShareOnDN
import app.otohari.core.SavedQueues
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import app.otohari.core.Continuation
import app.otohari.core.GuestDJContext
import app.otohari.core.GuestDJMode
import app.otohari.core.GuestDJPlanner
import app.otohari.core.GuestDJSource
import app.otohari.core.upcomingPage
import app.otohari.core.QueuePlacement
import app.otohari.core.QueueSuggestions
import kotlinx.coroutines.*
import okhttp3.OkHttpClient

/** One owner per signed-in session. Only local DN track IDs can become playback URLs. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LibraryPlayer(context: Context, private val session: DroppedNeedle.Session,
                    private val rememberQueue: Boolean, background: Boolean = false) {
    // Media3, Smart Fade and waveform reads use a separate transport from the API.
    private val http = OkHttpClient.Builder().addNetworkInterceptor(app.otohari.core.ServerAddress.localRoute).followRedirects(false).followSslRedirects(false)
        .addInterceptor { chain ->
            session.requireStreaming()
            chain.proceed(chain.request())
        }.build()
    private val processor = PlaybackSound.GainProcessor()
    private val outputMonitor = OutputMonitor(::updateOutput)
    private val playingSong = PlayingSong(context.applicationContext.cacheDir)
    private val bufferControl = MusicLoadControl(
        context.applicationContext.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice != false
    )
    private val local = ExoPlayer.Builder(context.applicationContext,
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
    private val engine: Player = speakers?.player ?: local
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
        private set
    private val order = MutableStateFlow(UpcomingOrder(0))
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

    private val skippedHistory = MutableStateFlow(0)
    val windowStart = skippedHistory.asStateFlow()
    private val paged = MutableStateFlow(false)
    val hasMoreSongs = paged.asStateFlow()
    // Zero for a complete queue, null while the server total is unknown.
    private val pendingCount = MutableStateFlow<Int?>(0)
    val remainingSongs = pendingCount.asStateFlow()
    private var continuation: Continuation? = null
        set(value) {
            field = value
            pendingCount.value = if (value == null) 0 else value.extent?.remaining
            paged.value = value != null
        }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // A UI request can outlive the TV activity's visible interval. Keep this
    // independent of queueID so leaving TV never breaks paging or queue editing.
    class PlayRequest internal constructor()
    private var pendingPlay: PlayRequest? = null
    private var advanceOccurrence: Long? = null
    private var away = false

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
        cancelPlayRequest()
        return true
    }

    val preview = PreviewPlayer(context.applicationContext, session, scope, engine, ::beginPreview)
    private val radio = QueueRadio(scope, session::autoplay)
    val radioStatus = radio.status
    private var stationRetry: Job? = null
    private val feed = StationFeed(scope) { station, songs -> station.next(session, songs) }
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


    fun startStation(station: Station, tracks: List<Track>, index: Int = 0) {
        if (index !in tracks.indices) return
        replace(QueueSnapshot(tracks, index, 0, Player.REPEAT_MODE_OFF, null), null, true)
        feed.attach(station)
        checkpoint()
        fillStation()
    }

    fun finishStation() {
        detachStation()
        checkpoint()
    }

    private fun detachStation() {
        if (feed.active) advanceOccurrence = null
        if (feed.waiting) sleep.abandonBoundary()
        stationRetry?.cancel()
        stationRetry = null
        feed.attach(null)
    }

    fun steer(vote: StationVote? = null) {
        if (feed.active && vote != null) advanceOccurrence = null
        fillStation(vote, retry = true)
    }

    private fun fillStation(vote: StationVote? = null, retry: Boolean = false) {
        if (session.offlineOnly || !feed.active || engine.repeatMode != Player.REPEAT_MODE_OFF ||
            !retry && (!engine.playWhenReady || engine.playerError != null)) return
        if (retry) stationRetry?.cancel()
        // Media3 can retain playWhenReady after the final song has finished.
        // A retry at that point loads the next song without authorizing playback.
        val alreadyEnded = engine.playbackState == Player.STATE_ENDED
        feed.request(queue, engine.currentMediaItemIndex, vote, retry, { engine.currentMediaItemIndex }) { songs, choice ->
            val advance = advanceOccurrence == occurrence.value && canRequestStationNext
            advanceOccurrence = null
            if (songs == null) {
                sleep.abandonBoundary()
                if (feed.status.value?.phase == StationPhase.Failed) {
                    stationRetry = scope.launch {
                        delay(StationFeed.RETRY_DELAY_MS)
                        stationRetry = null
                        if (engine.isPlaying) fillStation()
                    }
                } else if (engine.isPlaying) {
                    // A vote returned after the song changed. Recheck the new tail.
                    fillStation()
                }
                return@request
            }
            val next = engine.currentMediaItemIndex + 1
            val atEnd = engine.playbackState == Player.STATE_ENDED && next == queue.size
            val resume = atEnd && !alreadyEnded && !away && engine.playWhenReady && engine.playerError == null &&
                engine.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
            if (songs.isNotEmpty()) {
                val position = if (choice != null) next else queue.size
                val media = items(songs)
                order.value = order.value.inserted(position, songs.size, false)
                queue = queue.toMutableList().apply { addAll(position, songs) }
                if (atEnd && !resume) engine.pause()
                engine.addMediaItems(position, media)
                if (atEnd || advance) {
                    engine.seekToDefaultPosition(next)
                    if (engine.playWhenReady && (atEnd || engine.playbackState == Player.STATE_IDLE)) engine.prepare()
                }
                checkpoint()
            } else {
                sleep.abandonBoundary()
                checkpoint()
            }
            if (choice == StationVote.Less && !atEnd && !(advance && songs.isNotEmpty()) && engine.playWhenReady) {
                if (next in queue.indices) engine.seekToDefaultPosition(next) else engine.pause()
            }
        }
    }

    enum class Refill { Loading, Retry }
    private val refillState = MutableStateFlow<Refill?>(null)
    val queueRefill = refillState.asStateFlow()
    private var pending: Job? = null
    var queueID = 0L
        private set

    private val directory = context.applicationContext.noBackupFilesDir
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
    private val occurrenceId = MutableStateFlow(0L)
    val occurrence = occurrenceId.asStateFlow()
    private val waveformCache = WaveformDiskCache(
        java.io.File(context.applicationContext.cacheDir, "waveforms-v2"),
        session.offlineScope,
    )
    private val waveformAudio = WaveformAudio(
        context.applicationContext.cacheDir, http, { downloads?.file(it) },
        { if (preferences.online) preferences.selected() else null }, { downloads?.waveform(it) },
        waveformCache, playingSong::scan, stream = session::stream,
    )
    private val peaks = WaveformReader(waveformAudio::read)
    private val localWaveform = waveformAudio::readSaved
    private var prefetchJob: Job? = null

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
    private fun thumbnailKey(album: String, local: Boolean) = when {
        album.isBlank() -> ""
        local -> "local:$album"
        else -> "online:$album"
    }

    suspend fun queueThumbnail(song: Track, cacheOnly: Boolean = false) = withContext(Dispatchers.Main.immediate) {
        val local = cacheOnly || session.offlineOnly
        queueCovers.get(thumbnailKey(song.artworkId, local)) {
            val bytes = downloads?.cover(song) ?: session.cover(song, cacheOnly = local)
            decodeArtwork(bytes, maxEdge = 160)
        }
    }

    suspend fun albumThumbnail(albumId: String) = withContext(Dispatchers.Main.immediate) {
        if (albumId.isBlank() || '/' in albumId) return@withContext null
        val local = session.offlineOnly
        queueCovers.get(thumbnailKey(albumId, local)) {
            val bytes = downloads?.cover(albumId) ?: if (local || session.offlineOnly)
                session.cachedArtwork(albumId, null, null) else session.cover(albumId)
            decodeArtwork(bytes, maxEdge = 160)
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

    private val smart = SmartTransition(context.applicationContext, scope, local, session, http,
        preferences, downloads, processor, ::updateJoins)
    val smartFadeStatus get() = smart.status
    val smartFadeSummary get() = smart.summary
    private var advancingSpeaker = false
    private fun smartAdvance() = smart.advancing || advancingSpeaker
    private val reporter = ListenReporter(engine, session, offlineHistory, ::smartAdvance, { duration }) { current }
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
            (previous.output != null || preferences.equalizer.value.effective != previous.effective)) applySound()
    }

    fun setMusicPreset(name: String?) {
        preferences.music(name)
        applySound()
    }

    fun setReplayGain(mode: app.otohari.core.ReplayGain) {
        preferences.replay(mode)
        applySound()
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
        val manager = application.getSystemService(AudioManager::class.java)
        val usb = PrecisionAudioSink.findUsbDevice(manager)
        val exclusive = preferences.dsp.value.usbExclusiveMode
        if (usb == null) {
            processor.usbDacConnected = false
            processor.usbDeviceName = null
            if (!exclusive) {
                processor.bitPerfectBypass = false
                processor.usbFallbackReason = null
            }
            usbState.value = UsbDacState(
                connected = false,
                deviceName = null,
                exclusiveRequested = exclusive,
                bitPerfectActive = false,
                fallbackReason = if (exclusive) "No USB DAC connected" else null
            )
            return
        }
        val name = usb.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "USB Audio DAC"
        processor.usbDacConnected = true
        processor.usbDeviceName = name
        val rate = processor.activeSampleRate
        val depth = processor.activeBitDepth
        val encoding = processor.activeEncodingLabel
        val speedNotUnity = kotlin.math.abs(local.playbackParameters.speed - 1f) > 0.01f
        val active: Boolean
        val fallback: String?
        if (!exclusive) {
            active = false
            fallback = null
        } else if (speedNotUnity) {
            active = false
            fallback = "Playback speed must be 1.0× for bit-perfect mode"
        } else if (rate > 0) {
            active = processor.bitPerfectBypass
            fallback = if (active) null else processor.usbFallbackReason
        } else {
            val probe = PrecisionAudioSink.probeAndroidUsb(
                application, 48_000, 2, androidx.media3.common.C.ENCODING_PCM_16BIT
            )
            active = probe.supported
            fallback = if (active) null else probe.fallbackReason
        }
        usbState.value = UsbDacState(
            connected = true,
            deviceName = name,
            exclusiveRequested = exclusive,
            bitPerfectActive = active,
            fallbackReason = fallback,
            sampleRateHz = rate,
            bitDepth = depth,
            encodingLabel = encoding
        )
    }

    private fun applySound() {
        smart.cancel()
        refreshSound(tagsChanged = true)
        updateJoins()
    }

    // Publish both sides before Media3 decodes the next period. The same file can be queued twice.
    private fun updateJoins() {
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

    private fun refreshSound(transition: Boolean = false, tagsChanged: Boolean = false) {
        val options = preferences.effectiveSound()
        val tags = if (tagsChanged && options.gain != app.otohari.core.ReplayGain.Off)
            PlaybackSound.embedded(engine.currentTracks) else null
        sound.update(current, queue.getOrNull(engine.nextMediaItemIndex), options, tags, transition,
            engine.playbackState != Player.STATE_IDLE && preferences.online && speakers?.connected != true,
            smart = preferences.smartFade.value > 0)
    }

    private var cache: QueueCache? = null
    private val saved = MutableStateFlow<SavedQueues?>(null)
    val savedQueues = saved.asStateFlow()
    private val name = MutableStateFlow<QueueName?>(null)
    val queueName = name.asStateFlow()

    private data class Previous(val state: QueueSnapshot, val label: QueueName?, val playing: Boolean)
    private val previous = MutableStateFlow<Previous?>(null)
    val previousTitle = previous.map { it?.let { p ->
        (if (p.playing) "Resume · " else "Paused · ") + (p.label?.name ?: p.state.tracks[p.state.index].title)
    } }

    // The live Jam borrows the normal engine and listen reporter. The personal queue
    // and its undo slot remain the only recovery data on disk.
    private class Guest(val personal: Previous?, val undo: Previous?, val repeat: Int, val host: JamHost?) {
        var command: JamCommand = JamCommand.Check
        var job: Job? = null
        var song: Long? = null
        var driving = false
        var syncAgain = false
        var pausingForSync = false
        val updates = Channel<Unit>(Channel.CONFLATED)
        var live = false
    }
    private var guest: Guest? = null
    private val following = MutableStateFlow<JamPage?>(null)
    val listeningAlong = following.asStateFlow()
    private val held = MutableStateFlow(false)
    val jamPaused = held.asStateFlow()

    private fun hostControl(command: JamCommand): Boolean {
        val visit = guest ?: return false
        if (visit.host == null) return false
        if (!held.value && !visit.driving && visit.song != null) {
            visit.command = command
            visit.updates.trySend(Unit)
        }
        return true
    }

    fun listenAlong(page: JamPage, hosting: Boolean = false): Boolean {
        val jam = page.jam ?: return false
        if (if (hosting) !jam.canHostHere else !jam.canListenAlong) return false
        if (guest != null || !scope.isActive || away || session.offlineOnly ||
            speakers?.connected == true || engine.listeningSpeed != 1f || queueRestore?.isActive == true) return false
        cancelPlayRequest()
        preview.close()
        shareOnPause()
        engine.pause()
        checkpoint()
        val visit = Guest(capture()?.let { Previous(forStorage(it), name.value, false) }, previous.value,
            engine.repeatMode, if (hosting) JamHost(page) else null)
        guest = visit
        following.value = page
        visit.job = scope.launch {
            val sync = JamFollow(jam.id)
            var settleUntil = 0L
            val events = launch {
                session.jamEvents().collect {
                    visit.live = true
                    visit.updates.trySend(Unit)
                }
                if (visit.live) {
                    visit.live = false
                    visit.updates.trySend(Unit)
                }
            }
            try {
                while (isActive && guest === visit) {
                    val started = android.os.SystemClock.elapsedRealtime()
                    val remote = session.jams(following = page) ?: break
                    ensureActive()
                    if (guest !== visit || remote.jam?.id != jam.id || remote.jam?.host != hosting ||
                        speakers?.connected == true || engine.listeningSpeed != 1f || session.offlineOnly) break
                    val command = visit.command
                    visit.command = JamCommand.Check
                    val frame = visit.host?.update(session, remote, visit.song, engine.currentPosition.coerceAtLeast(0),
                        held.value, engine.playbackState == Player.STATE_ENDED, engine.isPlaying, command)
                    ensureActive()
                    if (guest !== visit || speakers?.connected == true || engine.listeningSpeed != 1f || session.offlineOnly) break
                    val fresh = frame?.page ?: remote
                    following.value = fresh
                    // A pause during transfer must not start audio or reclaim the player.
                    if (frame != null && held.value && visit.song != fresh.jam?.upcoming?.first()?.id) break
                    if (!held.value) {
                        val rejoin = visit.syncAgain
                        if (rejoin) {
                            sync.rejoin()
                            visit.syncAgain = false
                        }
                        val now = android.os.SystemClock.elapsedRealtime()
                        val move = frame?.move ?: sync.next(fresh.jam, now, now - started, engine.currentPosition.coerceAtLeast(0),
                            engine.isPlaying && seekable, preferences.selected().codec != Codec.Original,
                            engine.playbackState == Player.STATE_ENDED)
                        if (move == JamMove.Stop) break
                        visit.driving = true
                        try {
                            when (move) {
                                is JamMove.Start -> {
                                    settleUntil = now + 2000L
                                    val id = checkNotNull(fresh.jam).upcoming.first().id
                                    if (id == visit.song && engine.playerError == null && seekable &&
                                        engine.playbackState == Player.STATE_READY) {
                                        seekPosition(move.offsetMs)
                                        engine.play()
                                    } else {
                                        visit.song = id
                                        replace(QueueSnapshot(listOf(move.track), 0, move.offsetMs, 0, null),
                                            null, true, temporary = true)
                                    }
                                }
                                JamMove.Wait -> {
                                    if (hosting && engine.playbackState == Player.STATE_ENDED) break
                                    engine.pause()
                                }
                                is JamMove.Seek -> {
                                    seekPosition(move.offsetMs)
                                    if (hosting && rejoin) engine.play()
                                }
                                JamMove.Stay -> if (hosting && rejoin && fresh.jam?.playing == true) {
                                    if (engine.playerError != null) engine.prepare()
                                    engine.play()
                                }
                                JamMove.Stop -> Unit
                            }
                        } finally { visit.driving = false }
                    }
                    // Coalesce bursts. Correct startup drift after the decoder settles, then
                    // rely on events with an occasional full check in case a proxy buffers them.
                    val remaining = settleUntil - android.os.SystemClock.elapsedRealtime()
                    val interval = if (remaining > 0) remaining else if (visit.live) 15000L else 2000L
                    withTimeoutOrNull(interval) { visit.updates.receive() }
                    delay(100)
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { /* Never play stale host instructions after a failed read. */ }
              finally {
                  events.cancel()
                  if (guest === visit) stopListeningAlong()
                  // A late cleanup may only pause the exact player that this visit claimed.
                  if (visit.host != null && !session.offlineOnly) withContext(NonCancellable) {
                      withTimeoutOrNull(5000) { runCatching { visit.host.release(session) } }
                  }
              }
        }
        return true
    }

    fun playJamSong(jam: String, from: Long, song: Long) {
        if (following.value?.jam?.id == jam && guest?.song == from)
            hostControl(JamCommand.Select(from, song))
    }

    fun pauseJam(pause: Boolean) {
        val visit = guest ?: return
        held.value = pause
        if (pause) {
            engine.pause()
            if (visit.host != null) visit.updates.trySend(Unit)
        } else {
            visit.syncAgain = true
            visit.updates.trySend(Unit)
        }
    }

    fun stopListeningAlong() {
        val visit = guest ?: return
        guest = null
        following.value = null
        held.value = false
        visit.job?.cancel()
        if (visit.song == null) return
        val personal = visit.personal
        if (personal != null) {
            replace(personal.state, personal.label, false, temporary = true)
        } else {
            replacing = true
            try {
                reporter.finish()
                engine.pause()
                engine.stop()
                queueID++
                queue = emptyList()
                order.value = UpcomingOrder(0)
                engine.clearMediaItems()
                engine.repeatMode = visit.repeat
            } finally { replacing = false }
        }
        previous.value = visit.undo
        checkpoint()
    }

    fun restorePrevious() {
        stopListeningAlong()
        val prior = previous.value ?: return
        sleep.cancel()
        replace(prior.state, prior.label, prior.playing)
    }

    private fun forStorage(state: QueueSnapshot): QueueSnapshot {
        if (replacing || speakers?.connected == true || engine.playerError != null ||
            (engine.playbackState != Player.STATE_READY && engine.playbackState != Player.STATE_ENDED) ||
            engine.currentMediaItemIndex != state.index) return state
        val entry = engine.currentMediaItem?.localConfiguration?.tag as? AudioEntry ?: return state
        return state.withPlaybackDuration(entry.track.id, entry.mappedDurationMs)
    }

    // Only an explicit local save may take a partial queue. Account saves require the complete selection.
    fun snapshot(): QueueSnapshot? = if (continuation == null && skippedHistory.value == 0) loadedSnapshot() else null

    fun loadedSnapshot(): QueueSnapshot? = capture()?.loadedCopy()?.let(::forStorage)

    private fun offlineIDs(): Set<String>? {
        if (!scope.isActive || !session.offlineOnly || feed.active || radio.waiting) return null
        return downloads?.status?.value?.takeIf { it.ready }?.songs?.mapTo(hashSetOf()) { it.track.id }
    }

    fun reviewOfflineQueue(): OfflineQueueReview? {
        val ids = offlineIDs() ?: return null
        return OfflineQueueReview.create(capture() ?: return null, queueID, occurrence.value, ids)
    }

    fun keepDownloads(review: OfflineQueueReview): Boolean {
        val ids = offlineIDs() ?: return false
        val state = review.confirm(capture() ?: return false, queueID, occurrence.value, ids) ?: return false
        sleep.cancel()
        replace(state, null, false)
        return true
    }

    // A linked player controls only the foreground listener's own local queue.
    // Preview, Jam, external receivers and a pending local play request take precedence.
    val handoffReady: Boolean get() = scope.isActive && !away && !replacing && !session.offlineOnly &&
        queueRestore?.isActive != true && pendingPlay == null && guest == null && !radio.waiting &&
        speakers?.connected != true && preview.status.value == null

    val handoffPlaying: Boolean get() = handoffReady && current != null && engine.playWhenReady &&
        engine.playbackState != Player.STATE_ENDED && engine.playerError == null &&
        engine.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

    fun handoffSnapshot(): QueueSnapshot? {
        if (!handoffReady || current == null || continuation != null || skippedHistory.value != 0 || feed.active) return null
        val offset = if (engine.playbackState == Player.STATE_ENDED) 0 else engine.currentPosition.coerceAtLeast(0)
        return QueueSnapshot(queue, engine.currentMediaItemIndex, offset, Player.REPEAT_MODE_OFF, null)
    }

    fun receiveHandoff(transfer: app.otohari.core.HandoffQueue) {
        check(handoffReady)
        sleep.cancel()
        replace(transfer.snapshot.copy(repeatMode = engine.repeatMode), null, transfer.playing)
    }

    fun accountSnapshot() = snapshot()?.takeIf { guest == null && !feed.active && !radio.waiting && it.canShareOnDN }

    // Permission lasts only for the queue the listener explicitly saved or loaded.
    private val sharing = MutableStateFlow<AccountQueue?>(null)
    val sharedQueue = sharing.asStateFlow()
    private val conflict = MutableStateFlow(false)
    val sharingStopped = conflict.asStateFlow()
    private var pauseSave: Job? = null

    fun shareOnPause(remote: AccountQueue? = null) {
        pauseSave?.cancel()
        pauseSave = null
        conflict.value = false
        sharing.value = remote
    }

    private fun sharePausedPosition() {
        val baseline = sharing.value ?: return
        if (session.offlineOnly || replacing || engine.playerError != null || engine.playbackState != Player.STATE_READY) return
        val snapshot = accountSnapshot() ?: return
        if (pauseSave?.isActive == true) {
            shareOnPause()
            conflict.value = true
            return
        }
        pauseSave = scope.launch {
            try {
                val saved = session.saveAccountQueue(baseline, snapshot)
                ensureActive()
                sharing.value = saved
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                ensureActive()
                sharing.value = null
                conflict.value = true
            }
        }
    }

    suspend fun resumeAccountQueue(before: AccountQueue) = loadCheckedQueue {
        session.recheckQueue(before).snapshot ?: throw AccountQueueChanged()
    }

    // Rechecking the source can take a network round trip. Do not replace a newer selection.
    // Capture and commit on Media3's application thread even for a background
    // caller. The server and archive readers dispatch their own blocking work.
    private suspend fun loadCheckedQueue(read: suspend () -> QueueSnapshot) = withContext(Dispatchers.Main.immediate) {
        val generation = queueID
        val songs = queue
        val index = engine.currentMediaItemIndex
        val state = read()
        currentCoroutineContext().ensureActive()
        if (!scope.isActive || session.offlineOnly || generation != queueID || queue !== songs ||
            index != engine.currentMediaItemIndex) throw AccountQueueChanged()
        sleep.cancel()
        replace(state, null, false)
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

    private var queueRestore: Job? = null
    suspend fun awaitQueueRestore() { queueRestore?.join() }

    fun connectQueue(owner: String) {
        preferences.connect(owner)
        refreshSound()
        processor.fades = preferences.fades.value
        if (saved.value != null || !scope.isActive) return
        if (!owner.substringAfterLast('.').matches(Regex("[0-9a-f]{64}"))) return
        val names = SavedQueues(directory, owner)
        saved.value = names
        if (!rememberQueue) return
        val store = QueueCache(directory, owner)
        cache = store
        // A queue can be opened and then emptied while the prior checkpoint is still loading.
        val openingQueue = queueID
        queueRestore = scope.launch {
            val recovery = store.load() ?: return@launch
            val saved = recovery.current
            suspend fun header(state: QueueSnapshot) = state.savedID?.let { id ->
                withContext(Dispatchers.IO) { runCatching { names.info(id) }.getOrNull() }
            }
            val label = header(saved)
            val undo = recovery.previous?.let { Previous(it, header(it), false) }
            if (queueID != openingQueue || queue.isNotEmpty() || cache !== store) return@launch
            val media = runCatching { items(saved.tracks) }.getOrNull() ?: return@launch
            queue = saved.tracks
            order.value = saved.order ?: UpcomingOrder(queue.size)
            skippedHistory.value = saved.windowStart
            continuation = saved.next
            name.value = label
            previous.value = undo
            // Never checkpoint an intermediate position while restoring repeat mode.
            replacing = true
            try {
                engine.repeatMode = saved.repeatMode
                feed.restore(saved.station)
                engine.setMediaItems(media, saved.index, saved.offsetMs)
            } finally { replacing = false }
        }
    }

    private var replacing = false
    private fun capture(): QueueSnapshot? {
        if (current == null) return null
        val offset = if (engine.playbackState == Player.STATE_ENDED) 0 else engine.currentPosition.coerceAtLeast(0)
        return QueueSnapshot(queue, engine.currentMediaItemIndex, offset, engine.repeatMode, continuation, order.value.snapshot(),
            feed.snapshot, name.value?.id, skippedHistory.value)
    }

    fun checkpoint() {
        val store = cache ?: return
        if (replacing || guest != null) return
        store.save(forStorage(capture() ?: return), previous.value?.state)
    }

    /** Switching to downloads closes both decks and rebinds the same queue paused.
     * Keep the offset, cursor, shuffle order, station and previous queue for reconnect. */
    fun setOfflineOnly(enabled: Boolean) {
        val files = downloads ?: return
        if (session.offlineOnly == enabled || !scope.isActive) return
        if (enabled) {
            stopListeningAlong()
            shareOnPause()
            speakers?.disconnect()
            // Undo must not start a streaming item after switching to offline mode.
            previous.value = previous.value?.copy(playing = false)
        }
        cancelPlayRequest()
        preferences.setMode(session, enabled)
        if (enabled) {
            guestDjJob?.cancel()
            guestDjJob = null
            preview.close()
            cancelRefill()
            stationRetry?.cancel()
            feed.restore(feed.snapshot)
            stopRadio()
            smart.cancel(clearCache = true)
            prefetchJob?.cancel()
            peaks.cancel()
            playingSong.select(null)
            engine.pause()
            http.dispatcher.cancelAll()
            reporter.finish()
            val state = capture()
            replacing = true
            try {
                engine.stop()
                if (state != null) engine.setMediaItems(items(queue), state.index, state.offsetMs)
            } finally { replacing = false }
            checkpoint()
        } else {
            refreshSound(tagsChanged = true)
            updateJoins()
            if (engine.isPlaying) refill()
        }
        offlineHistory?.networkPolicyChanged()
        files.networkPolicyChanged()
    }

    fun forgetQueue() {
        stopListeningAlong()
        cancelPlayRequest()
        guestDjJob?.cancel()
        guestDjJob = null
        guestDjState.value = GuestDJMode.Off
        guestDjPrefs.edit().remove("${session.offlineScope}.guestDJ").apply()
        guestDjInjectedIds.clear()
        guestDjRecentIds.clear()
        guestDjStreak = 0
        if (downloads != null) preferences.forgetMode(session)
        prefetchJob?.cancel()
        peaks.close()
        playingSong.select(null)
        offlineHistory?.close(forget = true)
        downloads?.close(forget = true)
        previous.value = null
        cache?.save(null)
        cache = null
    }

    private val guestDjPrefs = context.applicationContext.getSharedPreferences("guest-dj-v1", Context.MODE_PRIVATE)
    private val guestDjState = MutableStateFlow(
        GuestDJMode.restore(guestDjPrefs.getString("${session.offlineScope}.guestDJ", null))
    )
    val guestDJ: kotlinx.coroutines.flow.StateFlow<GuestDJMode> = guestDjState.asStateFlow()
    private var guestDjJob: Job? = null
    private val guestDjRecentIds = ArrayDeque<String>()
    private val guestDjInjectedIds = LinkedHashSet<String>()
    private var guestDjStreak = 0

    fun setGuestDJ(mode: GuestDJMode) {
        val changed = guestDjState.value != mode
        guestDjState.value = mode
        guestDjPrefs.edit().putString("${session.offlineScope}.guestDJ", mode.key).apply()
        guestDjJob?.cancel()
        guestDjJob = null
        if (!mode.active) {
            guestDjStreak = 0
            return
        }
        if (changed) {
            shapeQueueForCurrentTrack(ignoreCurrentInjected = true)
        }
    }

    private fun recordRecentTrack(id: String) {
        if (id.isBlank()) return
        guestDjRecentIds.remove(id)
        guestDjRecentIds.addLast(id)
        while (guestDjRecentIds.size > 200) guestDjRecentIds.removeFirst()
    }

    private fun shapeQueueForCurrentTrack(ignoreCurrentInjected: Boolean = false) {
        val mode = guestDjState.value
        if (!mode.active || !scope.isActive || away || replacing || guest != null ||
            feed.active || radio.waiting || preview.status.value != null ||
            engine.repeatMode == Player.REPEAT_MODE_ONE) return
        val originTrack = current ?: return
        val originIndex = engine.currentMediaItemIndex
        val originQueueID = queueID
        val originOccurrence = occurrence.value
        recordRecentTrack(originTrack.id)
        val currentInjected = !ignoreCurrentInjected && originTrack.id in guestDjInjectedIds
        val nextTrack = queue.getOrNull(originIndex + 1)
        val nextInjected = nextTrack != null && nextTrack.id in guestDjInjectedIds
        if (currentInjected || nextInjected) return
        val upcomingWindow = queue.drop(originIndex + 1).take(50)
        val recentSnapshot = guestDjRecentIds.toSet()
        val injectedSnapshot = guestDjInjectedIds.toSet()
        val streakSnapshot = guestDjStreak
        val localLibrary = downloads?.takeIf { it.status.value.ready }?.localLibrary()

        guestDjJob?.cancel()
        guestDjJob = scope.launch {
            val effectiveMode = if (session.offlineOnly && mode.requiresNetwork) GuestDJMode.OfflineLocal else mode
            val pool = try {
                GuestDJSource.loadPool(session, effectiveMode, originTrack, localLibrary)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                return@launch
            }
            ensureActive()
            if (!isActive || guestDjState.value != mode || queueID != originQueueID ||
                occurrence.value != originOccurrence || guest != null || away ||
                feed.active || radio.waiting || engine.repeatMode == Player.REPEAT_MODE_ONE) return@launch
            val planned = GuestDJPlanner.plan(
                GuestDJContext(
                    mode = effectiveMode,
                    currentTrack = originTrack,
                    upcomingQueue = upcomingWindow,
                    recentTrackIds = recentSnapshot,
                    injectedTrackIds = injectedSnapshot,
                    currentWasInjected = false,
                    nextWasInjected = false,
                    streakCount = streakSnapshot
                ),
                pool
            )
            val picks = if (session.offlineOnly) {
                planned.filter { downloads?.playable(it.id) != null }
            } else {
                planned
            }
            if (picks.isNotEmpty() && enqueueQuick(originQueueID, picks, QueuePlacement.Next)) {
                picks.forEach { guestDjInjectedIds.add(it.id) }
                guestDjStreak++
                checkpoint()
            }
        }
    }

    fun setAutoplay(enabled: Boolean) {
        preferences.setAutoplay(enabled)
        if (!enabled) stopRadio()
    }

    private fun stopRadio() {
        if (radio.waiting) sleep.abandonBoundary()
        radio.cancel()
    }

    private fun canContinue() = canAutoplayNext && engine.playWhenReady &&
        engine.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && engine.playerError == null

    // A delayed tap must never act like Next on a replacement queue.
    fun retryAutoplay(origin: Long, token: Long) {
        if (origin != queueID || token != occurrence.value || away || !scope.isActive ||
            radioStatus.value?.canRetry != true || !canAutoplayNext) return
        startRadio(manual = engine.playbackState != Player.STATE_ENDED)
    }

    private fun startRadio(manual: Boolean = false) {
        if (radio.waiting || !canAutoplayNext || (!manual && !canContinue())) return
        val original = queue
        val origin = occurrence.value
        radio.start(original, {
            original === queue && origin == occurrence.value && !away &&
                (if (manual) canAutoplayNext else canContinue() && engine.playbackState == Player.STATE_ENDED)
        },
            { songs ->
                val media = items(songs)
                val start = queue.size
                order.value = order.value.inserted(start, songs.size, false)
                queue = queue + songs
                engine.addMediaItems(media)
                engine.seekToDefaultPosition(start)
                // The original playWhenReady survives selection, including a paused skip.
                engine.prepare()
            }, sleep::abandonBoundary)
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
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refreshUsbDacState()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refreshUsbDacState()
    }

    init {
        processor.usbExclusiveMode = preferences.dsp.value.usbExclusiveMode
        processor.usbStateListener = Runnable { refreshUsbDacState() }
        application.getSystemService(AudioManager::class.java)?.registerAudioDeviceCallback(usbDeviceCallback, null)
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

    private fun items(tracks: List<Track>) = tracks.map { track ->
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

    fun playShuffled(tracks: List<Track>, next: Continuation? = null, server: Boolean = false) {
        if (tracks.isEmpty()) return
        val plan = preferences.shuffle.draw(tracks, server = server)
        play(plan.map { tracks[it] }, 0, next)
    }

    fun toggleShuffle() {
        val current = engine.currentMediaItemIndex
        val (next, indices) = order.value.toggle(current) {
            preferences.shuffle.draw(queue, it, upcoming = true)
        } ?: return
        detachStation()
        val first = indices.indices.firstOrNull { indices[it] != it }
        if (first == null) {
            order.value = next
            updateJoins()
            checkpoint()
            return
        }
        val end = indices.indices.last { indices[it] != it } + 1
        val updated = indices.map { queue[it] }
        val replacement = items(updated.subList(first, end))
        order.value = next
        queue = updated
        engine.replaceMediaItems(first, end, replacement)
        checkpoint()
    }

    private fun cancelRefill() {
        advanceOccurrence = null
        pending?.cancel()
        pending = null
        refillState.value = null
        sleep.abandonBoundary()
    }

    fun loadMoreSongs(origin: Long) {
        if (origin == queueID && refillState.value == null) refill(manual = true)
    }

    fun retryRefill() {
        if (refillState.value == Refill.Retry) refill(manual = true)
    }

    private fun refill(manual: Boolean = false) {
        if (session.offlineOnly || !scope.isActive || pending?.isActive == true) return
        val next = continuation ?: return
        val threshold = if (skippedHistory.value > 0 || queue.size >= 2_000) 25 else 5
        if (!manual && queue.size - player.currentMediaItemIndex > threshold) return
        val generation = queueID
        val alreadyEnded = engine.playbackState == Player.STATE_ENDED
        pending = scope.launch(start = CoroutineStart.LAZY) {
            refillState.value = Refill.Loading
            val page = try {
                next.upcomingPage({ queue }) {
                    val result = it.load(session, limit = 100)
                    ensureActive()
                    result
                }
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) {
                if (isActive && generation == queueID) {
                    sleep.abandonBoundary()
                    advanceOccurrence = null
                    refillState.value = Refill.Retry
                }
                return@launch
            }
            if (!isActive || generation != queueID || session.offlineOnly) return@launch
            val advance = advanceOccurrence == occurrence.value && nextNeedsPage
            advanceOccurrence = null
            val additions = page.additions
            val atEnd = engine.playbackState == Player.STATE_ENDED && engine.currentMediaItemIndex == queue.lastIndex
            if (additions.isEmpty()) {
                continuation = page.next
                refillState.value = if (page.next == null) null else Refill.Retry
                checkpoint()
                if (atEnd && !alreadyEnded && canContinue()) startRadio() else sleep.abandonBoundary()
                if (advance && page.next == null && !atEnd && engine.repeatMode == Player.REPEAT_MODE_ALL)
                    engine.seekToDefaultPosition(0)
                return@launch
            }
            refillState.value = null
            val trim = if (speakers?.connected == true || !engine.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) 0
                else order.value.removableHistory(engine.currentMediaItemIndex, additions.size, skippedHistory.value,
                    engine.repeatMode == Player.REPEAT_MODE_ALL)
            val start = queue.size - trim
            val (nextOrder, indices) = order.value.dropHistory(trim).page(additions.size)
            val pageTracks = indices.map { additions[it] }
            val media = items(pageTracks)
            // Keep Media3's active item and playback clock. Never checkpoint between timeline changes.
            replacing = true
            try {
                if (trim > 0) {
                    skippedHistory.value += trim
                    queue = queue.drop(trim)
                    engine.removeMediaItems(0, trim)
                }
                continuation = page.next
                order.value = nextOrder
                queue = queue + pageTracks
                // An explicit retry after playback ended should cue, never restart audio.
                if (atEnd && alreadyEnded) engine.pause()
                engine.addMediaItems(media)
            } finally { replacing = false }
            checkpoint()
            if (atEnd || advance) {
                // The seek can synchronously request another page for a short batch.
                pending = null
                engine.seekToDefaultPosition(start)
                if (engine.playWhenReady && (atEnd || engine.playbackState == Player.STATE_IDLE)) engine.prepare()
            }
        }
        pending?.start()
    }

    fun play(tracks: List<Track>, index: Int, next: Continuation? = null) {
        replace(QueueSnapshot(tracks, index, 0, guest?.repeat ?: engine.repeatMode, next), null, true)
        if (guest == null && guestDjState.value.active) {
            shapeQueueForCurrentTrack(ignoreCurrentInjected = true)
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

    private fun replace(state: QueueSnapshot, label: QueueName?, play: Boolean, temporary: Boolean = false) {
        if (!temporary) stopListeningAlong()
        require(state.index in state.tracks.indices)
        val sources = items(state.tracks)
        val prior = capture()?.let {
            Previous(forStorage(it), name.value, !session.offlineOnly && engine.playWhenReady && engine.playbackState != Player.STATE_ENDED &&
                engine.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && engine.playerError == null)
        }
        replacing = true
        try {
            guestDjJob?.cancel()
            guestDjJob = null
            if (!temporary) {
                guestDjInjectedIds.clear()
                guestDjStreak = 0
            }
            smart.cancel(clearCache = true)
            preview.close()
            detachStation()
            stopRadio()
            cancelPlayRequest()
            shareOnPause()
            queueID++
            cancelRefill()
            reporter.finish()
            if (!play) {
                engine.pause()
                engine.stop()
            }
            if (!temporary) previous.value = prior
            queue = state.tracks
            order.value = state.order ?: UpcomingOrder(queue.size)
            name.value = label
            skippedHistory.value = state.windowStart
            continuation = state.next
            engine.repeatMode = state.repeatMode
            feed.restore(state.station)
            engine.setMediaItems(sources, state.index, state.offsetMs)
        } finally { replacing = false }
        checkpoint()
        if (play) {
            engine.prepare()
            engine.play()
            refill()
        }
    }

    /** Capture once when a menu opens. enqueueQuick rechecks the live state at selection. */
    val manualQueueID: Long?
        get() = queueID.takeIf { current != null && guest == null && !feed.active && !radio.waiting }

    /** Manual picks may repeat a song. Never replace a queue or disconnect a station. */
    fun enqueueQuick(origin: Long, song: Track, placement: QueuePlacement) =
        enqueueQuick(origin, listOf(song), placement)

    fun enqueueQuick(origin: Long, tracks: List<Track>, placement: QueuePlacement): Boolean {
        if (tracks.isEmpty() || guest != null) return false
        val position = order.value.pickPosition(origin, queueID, queue.size, player.currentMediaItemIndex,
            feed.active || radio.waiting, placement) ?: return false
        insertTracks(tracks, position, placement)
        return true
    }

    /** Never start a new queue or detach a running station from a stale suggestions screen. */
    fun enqueueSuggestion(origin: Long, song: Track): Boolean {
        if (QueueSuggestions(listOf(song)).available(queue).isEmpty()) return false
        return enqueueQuick(origin, song, QueuePlacement.UpNext)
    }

    fun enqueue(tracks: List<Track>, placement: QueuePlacement) {
        if (tracks.isEmpty()) return
        stopListeningAlong()
        if (queue.isEmpty()) return play(tracks, 0)
        insertTracks(tracks, order.value.insertion(player.currentMediaItemIndex, placement), placement)
    }

    private fun insertTracks(tracks: List<Track>, position: Int, placement: QueuePlacement) {
        stopRadio()
        detachStation()
        val media = items(tracks)
        order.value = order.value.inserted(position, tracks.size, placement != QueuePlacement.End)
        queue = queue.toMutableList().apply { addAll(position, tracks) }
        engine.addMediaItems(position, media)
    }

    fun moveUpcoming(from: Int, to: Int, prioritize: Boolean = false) {
        val target = UpcomingEdit.open(from, engine.currentMediaItemIndex, occurrence.value, queue, order.value) ?: return
        editQueue(target, to, prioritize)
    }

    /** Keep the actual Media3 item when only its position changes, even across duplicate IDs. */
    fun editQueue(target: UpcomingEdit, to: Int?, prioritize: Boolean = false): Boolean {
        if (guest != null || !target.matches(engine.currentMediaItemIndex, occurrence.value, queue, order.value)) return false
        val change = target.change(to, prioritize) ?: return false
        if (change.index == null && continuation != null) return false
        if (to == null || to != target.position) {
            if (!engine.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return false
        }
        detachStation()
        stopRadio()
        if (change.index == null) {
            replacing = true
            try {
                cancelPlayRequest()
                cancelRefill()
                sleep.cancel()
                smart.cancel()
                preview.close()
                reporter.finish()
                engine.pause()
                engine.stop()
                queueID++
                previous.value = null
                name.value = null
                skippedHistory.value = 0
                queue = emptyList()
                order.value = UpcomingOrder(0)
                engine.clearMediaItems()
                cache?.save(null)
            } finally { replacing = false }
            return true
        }
        if (change.replaceCurrent) {
            cancelPlayRequest()
            smart.cancel()
            // Removing the final item otherwise leaves Media3 ended. Cue its predecessor first.
            if (target.position == queue.lastIndex) engine.seekToDefaultPosition(target.position - 1)
        }
        queue = change.queue
        order.value = change.order
        if (to == null) engine.removeMediaItem(target.position)
        else if (to != target.position) engine.moveMediaItem(target.position, to)
        checkpoint()
        refill()
        return true
    }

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
    fun stopVisuals() = processor.levels.stop()

    fun release() {
        stopListeningAlong()
        shareOnPause()
        cancelRecovery()
        application.unregisterReceiver(routeLoss)
        application.getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(usbDeviceCallback)
        processor.usbStateListener = null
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
