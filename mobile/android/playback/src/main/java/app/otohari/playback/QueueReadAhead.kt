package app.otohari.playback

import app.otohari.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.withLock

/** Main-thread scheduling. A completed window stays remembered until the queue or connection changes. */
internal class QueueReadAhead(
    private val scope: CoroutineScope, private val network: PlaybackPreferences,
    private val disk: OfflineLibrary, private val cache: PlaybackCacheWriter,
    private val state: StateFlow<DownloadState>,
    private val transfer: AheadTransfer, private val local: () -> Map<String, SavedTrack>,
    private val publish: (List<SavedTrack>) -> Unit
) {
    private data class Window(val current: String, val songs: List<Track>, val profile: AheadProfile)
    private var window: Window? = null
    private var job: Job? = null
    private var currentID: String? = null
    private var cleared: String? = null

    fun stop() {
        window = null
        job?.cancel()
        job = null
    }

    fun clear() {
        cleared = currentID
        stop()
    }

    fun follow(queue: List<Track>, current: Int, one: Boolean, all: Boolean, sleep: Int, allowed: Boolean) {
        val now = queue.getOrNull(current)?.id ?: return stop()
        currentID = now
        if (cleared == now) return stop()
        cleared = null
        val status = state.value
        if (!allowed || !status.ready || status.busy || status.recoveryError || status.expired) return stop()
        val policy = status.index?.policy ?: return stop()
        val profile = runCatching { network.aheadProfile(policy) }.getOrNull() ?: return stop()
        val songs = profile.settings.upcoming(queue, current, one, all, sleep)
        val next = Window(now, songs, profile)
        if (window == next) return
        stop()
        window = next
        if (songs.isEmpty()) return
        job = scope.launch {
            try {
                val nearer = mutableSetOf(now)
                val connected = { network.aheadProfile(policy) == profile }
                for (song in songs) {
                    ensureActive()
                    if (!connected()) break
                    if (eligible(song)) {
                        val keep = nearer + cache.protectedIDs()
                        val room = policy.cacheBytes - keep.sumOf { local()[it]?.takeIf { row -> row.cached }?.bytes ?: 0L }
                        if (room <= 0) break
                        transfer.fetch(song, profile, room, connected) { file, bytes ->
                            withContext(Dispatchers.Main) {
                                cache.storage.withLock {
                                    if (window !== next || !connected() || !eligible(song)) return@withLock
                                    val protected = nearer + cache.protectedIDs()
                                    // Once a complete file is committed, publish its index even if a skip arrives.
                                    withContext(NonCancellable) {
                                        val saved = withContext(Dispatchers.IO) {
                                            disk.installCache(song, file, bytes, protected, profile)
                                        }
                                        if (saved != null && scope.isActive) publish(saved)
                                    }
                                }
                            }
                        }
                    }
                    nearer.add(song.id)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Keep normal playback independent of optional transfers. */ }
        }
    }

    private fun eligible(song: Track): Boolean {
        val status = state.value
        return !status.busy && status.index?.excludes(song.id) == false && song.id !in local() &&
            status.unfinished.none { it.id == song.id }
    }
}
