package app.otohari.playback

import app.otohari.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One owner per remembered phone session. Media3 opens on a loader thread, playback events arrive on main. */
internal class PlaybackCacheWriter(
    private val scope: CoroutineScope, private val disk: OfflineLibrary,
    private val permission: suspend () -> Unit, private val eligible: (Track) -> DownloadPolicy?,
    private val pendingEdits: () -> Set<String>, private val update: (List<SavedTrack>) -> Unit
) {
    val storage = Mutex()
    private val captures = mutableMapOf<AudioEntry, PlaybackCapture>()
    private var playing: AudioEntry? = null
    private var inUse = emptySet<String>()
    @Volatile private var generation = 0L

    @Synchronized fun observe(current: AudioEntry?, next: AudioEntry?, started: Boolean) {
        inUse = setOfNotNull(current?.track?.id, next?.track?.id)
        captures.keys.toList().filter { it !== current && it !== next }.forEach { captures.remove(it)?.retire() }
        if (playing !== current) playing = null
        if (started && current != null && current !== playing) {
            playing = current
            captures[current]?.activate()
        }
    }

    @Synchronized fun invalidate() {
        generation++
        captures.values.forEach { it.abort() }
        captures.clear()
    }

    @Synchronized fun protectedIDs() = inUse + pendingEdits()

    fun capture(entry: AudioEntry): PlaybackCapture? {
        val token = generation
        val song = entry.track
        val policy = runCatching { eligible(song) }.getOrNull() ?: return null
        return synchronized(this) {
            if (token != generation || !scope.isActive) return null
            captures[entry]?.takeIf { it.active }?.let { return it }
            if (entry !in captures && captures.size >= 2) return null
            val result = PlaybackCapture(scope, policy.cacheBytes, disk::captureFile) { file, size ->
                if (token != generation || eligible(song) == null) return@PlaybackCapture
                // Streaming permission alone never grants a durable offline copy.
                permission()
                withContext(Dispatchers.Main) {
                    storage.withLock {
                        if (token != generation || eligible(song) == null) return@withLock
                        val keep = protectedIDs()
                        val saved = withContext(Dispatchers.IO) { disk.installCache(song, file, size, keep) }
                        if (saved != null) update(saved)
                    }
                }
            }
            captures[entry] = result
            if (playing === entry) result.activate()
            result
        }
    }
}
