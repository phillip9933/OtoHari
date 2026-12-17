package app.otohari.playback

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Confined to the player dispatcher. Only mounted rows subscribe, never the entire queue. */
internal class QueueThumbnails<T : Any>(private val scope: CoroutineScope) {
    private class Load<T>(val job: Deferred<T?>, var users: Int = 0)
    private val pending = mutableMapOf<String, Load<T>>()
    private val slots = Semaphore(2)
    // At 160 × 160 ARGB pixels, 40 thumbnails take at most 4 MiB.
    private val images = LinkedHashMap<String, T>(40, 0.75f, true)

    suspend fun get(album: String, read: suspend () -> T?): T? {
        if (album.isBlank()) return null
        images[album]?.let { return it }
        val load = pending.getOrPut(album) {
            Load(scope.async(start = CoroutineStart.LAZY) {
                // Skip rows that only flash past during a fling.
                delay(90)
                val image = try { slots.withPermit { read() } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                ensureActive()
                if (image != null) {
                    images[album] = image
                    if (images.size > 40) images.remove(images.keys.first())
                }
                image
            })
        }
        load.users++
        try { return load.job.await() }
        finally {
            if (--load.users == 0) {
                pending.remove(album)
                load.job.cancel()
            }
        }
    }
}
