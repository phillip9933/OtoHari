@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.otohari.playback

import android.os.SystemClock
import androidx.media3.common.Player
import app.otohari.core.Codec
import app.otohari.core.GuestDJContext
import app.otohari.core.GuestDJMode
import app.otohari.core.GuestDJPlanner
import app.otohari.core.GuestDJSource
import app.otohari.core.JamCommand
import app.otohari.core.JamFollow
import app.otohari.core.JamHost
import app.otohari.core.JamMove
import app.otohari.core.JamPage
import app.otohari.core.QueuePlacement
import app.otohari.core.QueueSnapshot
import app.otohari.core.Station
import app.otohari.core.StationVote
import app.otohari.core.Track
import app.otohari.core.UpcomingOrder
import app.otohari.core.canHostHere
import app.otohari.core.canListenAlong
import app.otohari.core.jamEvents
import app.otohari.core.jams
import app.otohari.playback.LibraryPlayer.Guest
import app.otohari.playback.LibraryPlayer.Previous
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun LibraryPlayer.performStartStation(station: Station, tracks: List<Track>, index: Int = 0) {
    if (index !in tracks.indices) return
    replace(QueueSnapshot(tracks, index, 0, Player.REPEAT_MODE_OFF, null), null, true)
    feed.attach(station)
    checkpoint()
    fillStation()
}

internal fun LibraryPlayer.detachStation() {
    if (feed.active) advanceOccurrence = null
    if (feed.waiting) sleep.abandonBoundary()
    stationRetry?.cancel()
    stationRetry = null
    feed.attach(null)
}

internal fun LibraryPlayer.fillStation(vote: StationVote? = null, retry: Boolean = false) {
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

internal fun LibraryPlayer.hostControl(command: JamCommand): Boolean {
    val visit = guest ?: return false
    if (visit.host == null) return false
    if (!held.value && !visit.driving && visit.song != null) {
        visit.command = command
        visit.updates.trySend(Unit)
    }
    return true
}

internal fun LibraryPlayer.performListenAlong(page: JamPage, hosting: Boolean = false): Boolean {
    val jam = page.jam ?: return false
    if (if (hosting) !jam.canHostHere else !jam.canListenAlong) return false
    if (guest != null || !scope.isActive || away || session.offlineOnly ||
        speakers?.connected == true || engine.listeningSpeed != 1f || queueRestore?.isActive == true) return false
    cancelPlayRequest()
    preview.close()
    shareOnPause()
    engine.pause()
    checkpoint()
    val visit = Guest(
        capture()?.let { Previous(forStorage(it), name.value, false) },
        previous.value,
        engine.repeatMode,
        if (hosting) JamHost(page) else null
    )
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
                val started = SystemClock.elapsedRealtime()
                val remote = session.jams(following = page) ?: break
                ensureActive()
                if (guest !== visit || remote.jam?.id != jam.id || remote.jam?.host != hosting ||
                    speakers?.connected == true || engine.listeningSpeed != 1f || session.offlineOnly) break
                val command = visit.command
                visit.command = JamCommand.Check
                val frame = visit.host?.update(
                    session, remote, visit.song, engine.currentPosition.coerceAtLeast(0),
                    held.value, engine.playbackState == Player.STATE_ENDED, engine.isPlaying, command
                )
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
                    val now = SystemClock.elapsedRealtime()
                    val move = frame?.move ?: sync.next(
                        fresh.jam, now, now - started, engine.currentPosition.coerceAtLeast(0),
                        engine.isPlaying && seekable, preferences.selected().codec != Codec.Original,
                        engine.playbackState == Player.STATE_ENDED
                    )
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
                                    replace(
                                        QueueSnapshot(listOf(move.track), 0, move.offsetMs, 0, null),
                                        null, true, temporary = true
                                    )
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
                val remaining = settleUntil - SystemClock.elapsedRealtime()
                val interval = if (remaining > 0) remaining else if (visit.live) 15000L else 2000L
                withTimeoutOrNull(interval) { visit.updates.receive() }
                delay(100)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            /* Never play stale host instructions after a failed read. */
        } finally {
            events.cancel()
            if (guest === visit) performStopListeningAlong()
            // A late cleanup may only pause the exact player that this visit claimed.
            if (visit.host != null && !session.offlineOnly) withContext(NonCancellable) {
                withTimeoutOrNull(5000) { runCatching { visit.host.release(session) } }
            }
        }
    }
    return true
}

internal fun LibraryPlayer.performPlayJamSong(jam: String, from: Long, song: Long) {
    if (following.value?.jam?.id == jam && guest?.song == from)
        hostControl(JamCommand.Select(from, song))
}

internal fun LibraryPlayer.performPauseJam(pause: Boolean) {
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

internal fun LibraryPlayer.performStopListeningAlong() {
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

internal fun LibraryPlayer.performRestorePrevious() {
    performStopListeningAlong()
    val prior = previous.value ?: return
    sleep.cancel()
    replace(prior.state, prior.label, prior.playing)
}

internal fun LibraryPlayer.performSetGuestDJ(mode: GuestDJMode) {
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

internal fun LibraryPlayer.recordRecentTrack(id: String) {
    if (id.isBlank()) return
    guestDjRecentIds.remove(id)
    guestDjRecentIds.addLast(id)
    while (guestDjRecentIds.size > 200) guestDjRecentIds.removeFirst()
}

internal fun LibraryPlayer.shapeQueueForCurrentTrack(ignoreCurrentInjected: Boolean = false) {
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

internal fun LibraryPlayer.stopRadio() {
    if (radio.waiting) sleep.abandonBoundary()
    radio.cancel()
}

internal fun LibraryPlayer.canContinue() = canAutoplayNext && engine.playWhenReady &&
    engine.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && engine.playerError == null

internal fun LibraryPlayer.startRadio(manual: Boolean = false) {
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
