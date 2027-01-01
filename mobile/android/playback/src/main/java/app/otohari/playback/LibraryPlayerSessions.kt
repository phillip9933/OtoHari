@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.otohari.playback

import android.os.SystemClock
import androidx.media3.common.Player
import app.otohari.core.Codec
import app.otohari.core.GuestDJBoundary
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
import app.otohari.core.QueueSuggestions
import app.otohari.core.Station
import app.otohari.core.StationResume
import app.otohari.core.StationVote
import app.otohari.core.Track
import app.otohari.core.UpcomingOrder
import app.otohari.core.canHostHere
import app.otohari.core.canListenAlong
import app.otohari.core.jamEvents
import app.otohari.core.jams
import app.otohari.core.soundStatus
import app.otohari.playback.LibraryPlayer.Guest
import app.otohari.playback.LibraryPlayer.Previous
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun LibraryPlayer.performStartStation(station: Station, tracks: List<Track>, index: Int = 0) {
    if (index !in tracks.indices) return
    replace(QueueSnapshot(tracks, index, 0, Player.REPEAT_MODE_OFF, null,
        station = StationResume(station, false)), null, true)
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

// Status was introduced with Queue DJ. Cache it per player, never across accounts.
internal suspend fun LibraryPlayer.loadGuestDJAvailability() {
    if (session.offlineOnly || (guestDjSound.value != null &&
        SystemClock.elapsedRealtime() - guestDjCheckedAt < 300_000L)) return
    val available = try {
        session.soundStatus().enabled
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        false
    }
    if (!session.offlineOnly) {
        guestDjSound.value = available
        guestDjCheckedAt = SystemClock.elapsedRealtime()
    }
}

internal fun LibraryPlayer.performSetGuestDJ(mode: GuestDJMode) {
    if (guestDjState.value == mode) return
    guestDjAnchor = null
    guestDjState.value = mode
    guestDjPrefs.edit().putString("${session.offlineScope}.guestDJ", mode.key).apply()
    guestDjJob?.cancel()
    guestDjJob = null
    if (!mode.active) {
        guestDjStreak = 0
        return
    }
    shapeQueueForCurrentTrack()
}

internal fun LibraryPlayer.recordRecentTrack(id: String) {
    if (id.isBlank()) return
    guestDjRecentIds.remove(id)
    guestDjRecentIds.addLast(id)
    while (guestDjRecentIds.size > 200) guestDjRecentIds.removeFirst()
}

private fun LibraryPlayer.guestDJBoundary(): GuestDJBoundary? {
    if (!scope.isActive || away || replacing || guest != null || feed.active || radio.waiting ||
        preview.status.value != null || engine.playbackState == Player.STATE_ENDED || engine.playerError != null) return null
    return GuestDJBoundary.capture(guestDjState.value, queueID, occurrence.value, queue,
        engine.currentMediaItemIndex, order.value, guestDjInjectedIds, engine.repeatMode,
        canPageForward, session.offlineOnly)
}

internal fun LibraryPlayer.shapeQueueForCurrentTrack() {
    guestDjJob?.cancel()
    val originTrack = current ?: return
    if (guestDjState.value.active) recordRecentTrack(originTrack.id)
    if (guestDjState.value == GuestDJMode.Freeze && guestDjAnchor == null) guestDjAnchor = originTrack.id
    val boundary = guestDJBoundary() ?: return
    if (queue.getOrNull(boundary.index)?.id != originTrack.id) return
    val mode = if (boundary.offlineOnly) GuestDJMode.OfflineLocal else boundary.mode
    val saved = downloads?.takeIf { it.status.value.ready }

    guestDjJob = scope.launch {
        if (guestDJBoundary() != boundary) return@launch
        val serverPicks: List<Track>?
        val pool = try {
            if (mode.serverMode != null) loadGuestDJAvailability()
            ensureActive()
            if (guestDJBoundary() != boundary) return@launch
            serverPicks = if (mode.serverMode != null && guestDjSound.value == true) {
                val upcoming = queue.asSequence().drop(boundary.index + 1).take(100).map { it.id }.toList()
                GuestDJSource.serverPicks(session, mode, originTrack, queue.getOrNull(boundary.index + 1),
                    guestDjAnchor, upcoming + guestDjRecentIds.toList().asReversed())
            } else null
            if (serverPicks == null) {
                if (mode.serverOnly) return@launch
                val library = withContext(Dispatchers.Default) { saved?.localLibrary() }
                GuestDJSource.loadPool(session, mode, originTrack, library)
            } else null
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return@launch
        }
        ensureActive()
        if (guestDJBoundary() != boundary) return@launch
        // Freeze player-owned collections before leaving the application thread.
        val context = GuestDJContext(
            mode = mode,
            currentTrack = originTrack,
            upcomingQueue = queue.drop(boundary.index + 1),
            recentTrackIds = guestDjRecentIds.toSet(),
            injectedTrackIds = guestDjInjectedIds.toSet(),
            streakCount = guestDjStreak
        )
        val planned = serverPicks ?: withContext(Dispatchers.Default) { GuestDJPlanner.plan(context, checkNotNull(pool)) }
        if (planned.isEmpty()) return@launch
        val playable = if (mode == GuestDJMode.OfflineLocal) withContext(Dispatchers.IO) {
            planned.filter { saved?.playable(it.id) != null }
        } else planned
        if (guestDJBoundary() != boundary) return@launch
        val picks = boundary.available(playable, queue)
        if (picks.isNotEmpty() && enqueueQuick(boundary.queueID, picks, QueuePlacement.UpNext)) {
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
