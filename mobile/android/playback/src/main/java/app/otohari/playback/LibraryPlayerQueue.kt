@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.otohari.playback

import androidx.media3.common.Player
import app.otohari.core.AccountQueueChanged
import app.otohari.core.Continuation
import app.otohari.core.GuestDJMode
import app.otohari.core.HandoffQueue
import app.otohari.core.OfflineQueueReview
import app.otohari.core.QueueName
import app.otohari.core.QueuePlacement
import app.otohari.core.QueueSnapshot
import app.otohari.core.SavedQueues
import app.otohari.core.Track
import app.otohari.core.UpcomingEdit
import app.otohari.core.UpcomingOrder
import app.otohari.core.saveAccountQueue
import app.otohari.core.upcomingPage
import app.otohari.playback.LibraryPlayer.Previous
import app.otohari.playback.LibraryPlayer.Refill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun LibraryPlayer.forStorage(state: QueueSnapshot): QueueSnapshot {
    if (replacing || speakers?.connected == true || engine.playerError != null ||
        (engine.playbackState != Player.STATE_READY && engine.playbackState != Player.STATE_ENDED) ||
        engine.currentMediaItemIndex != state.index) return state
    val entry = engine.currentMediaItem?.localConfiguration?.tag as? AudioEntry ?: return state
    return state.withPlaybackDuration(entry.track.id, entry.mappedDurationMs)
}

internal fun LibraryPlayer.offlineIDs(): Set<String>? {
    if (!scope.isActive || !session.offlineOnly || feed.active || radio.waiting) return null
    return downloads?.status?.value?.takeIf { it.ready }?.songs?.mapTo(hashSetOf()) { it.track.id }
}

internal fun LibraryPlayer.performReviewOfflineQueue(): OfflineQueueReview? {
    val ids = offlineIDs() ?: return null
    return OfflineQueueReview.create(capture() ?: return null, queueID, occurrence.value, ids)
}

internal fun LibraryPlayer.performKeepDownloads(review: OfflineQueueReview): Boolean {
    val ids = offlineIDs() ?: return false
    val state = review.confirm(capture() ?: return false, queueID, occurrence.value, ids) ?: return false
    sleep.cancel()
    replace(state, null, false)
    return true
}

internal fun LibraryPlayer.performHandoffSnapshot(): QueueSnapshot? {
    if (!handoffReady || current == null || continuation != null || skippedHistory.value != 0 || feed.active) return null
    val offset = if (engine.playbackState == Player.STATE_ENDED) 0 else engine.currentPosition.coerceAtLeast(0)
    return QueueSnapshot(queue, engine.currentMediaItemIndex, offset, Player.REPEAT_MODE_OFF, null)
}

internal fun LibraryPlayer.performReceiveHandoff(transfer: HandoffQueue) {
    check(handoffReady)
    sleep.cancel()
    replace(transfer.snapshot.copy(repeatMode = engine.repeatMode), null, transfer.playing)
}

internal fun LibraryPlayer.sharePausedPosition() {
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ensureActive()
            sharing.value = null
            conflict.value = true
        }
    }
}

// Rechecking the source can take a network round trip. Do not replace a newer selection.
// Capture and commit on Media3's application thread even for a background
// caller. The server and archive readers dispatch their own blocking work.
internal suspend fun LibraryPlayer.loadCheckedQueue(read: suspend () -> QueueSnapshot) = withContext(Dispatchers.Main.immediate) {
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

internal fun LibraryPlayer.performConnectQueue(owner: String) {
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

internal fun LibraryPlayer.capture(): QueueSnapshot? {
    if (current == null) return null
    val offset = if (engine.playbackState == Player.STATE_ENDED) 0 else engine.currentPosition.coerceAtLeast(0)
    return QueueSnapshot(
        queue, engine.currentMediaItemIndex, offset, engine.repeatMode, continuation,
        order.value.snapshot(), feed.snapshot, name.value?.id, skippedHistory.value
    )
}

internal fun LibraryPlayer.performSetOfflineOnly(enabled: Boolean) {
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

internal fun LibraryPlayer.performForgetQueue() {
    stopListeningAlong()
    cancelPlayRequest()
    guestDjJob?.cancel()
    guestDjJob = null
    guestDjState.value = GuestDJMode.Off
    guestDjPrefs.edit().remove("${session.offlineScope}.guestDJ").apply()
    guestDjInjectedIds.clear()
    guestDjAnchor = null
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

internal fun LibraryPlayer.performPlayShuffled(tracks: List<Track>, next: Continuation? = null, server: Boolean = false) {
    if (tracks.isEmpty()) return
    val plan = preferences.shuffle.draw(tracks, server = server)
    play(plan.map { tracks[it] }, 0, next)
}

internal fun LibraryPlayer.performToggleShuffle() {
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

internal fun LibraryPlayer.cancelRefill() {
    advanceOccurrence = null
    pending?.cancel()
    pending = null
    refillState.value = null
    sleep.abandonBoundary()
}

internal fun LibraryPlayer.refill(manual: Boolean = false) {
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
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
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
        else order.value.removableHistory(
            engine.currentMediaItemIndex, additions.size, skippedHistory.value,
            engine.repeatMode == Player.REPEAT_MODE_ALL
        )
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

internal fun LibraryPlayer.replace(state: QueueSnapshot, label: QueueName?, play: Boolean, temporary: Boolean = false) {
    if (!temporary) stopListeningAlong()
    require(state.index in state.tracks.indices)
    val sources = items(state.tracks)
    val prior = capture()?.let {
        Previous(
            forStorage(it), name.value,
            !session.offlineOnly && engine.playWhenReady && engine.playbackState != Player.STATE_ENDED &&
                engine.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && engine.playerError == null
        )
    }
    replacing = true
    try {
        guestDjJob?.cancel()
        guestDjJob = null
        if (!temporary) {
            guestDjInjectedIds.clear()
            guestDjAnchor = null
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

internal fun LibraryPlayer.performEnqueueQuick(origin: Long, tracks: List<Track>, placement: QueuePlacement): Boolean {
    if (tracks.isEmpty() || guest != null) return false
    val position = order.value.pickPosition(
        origin, queueID, queue.size, player.currentMediaItemIndex,
        feed.active || radio.waiting, placement
    ) ?: return false
    insertTracks(tracks, position, placement)
    return true
}

internal fun LibraryPlayer.performEnqueue(tracks: List<Track>, placement: QueuePlacement) {
    if (tracks.isEmpty()) return
    stopListeningAlong()
    if (queue.isEmpty()) return play(tracks, 0)
    insertTracks(tracks, order.value.insertion(player.currentMediaItemIndex, placement), placement)
}

internal fun LibraryPlayer.insertTracks(tracks: List<Track>, position: Int, placement: QueuePlacement) {
    stopRadio()
    detachStation()
    val media = items(tracks)
    order.value = order.value.inserted(position, tracks.size, placement != QueuePlacement.End)
    queue = queue.toMutableList().apply { addAll(position, tracks) }
    engine.addMediaItems(position, media)
}

internal fun LibraryPlayer.performEditQueue(target: UpcomingEdit, to: Int?, prioritize: Boolean = false): Boolean {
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
