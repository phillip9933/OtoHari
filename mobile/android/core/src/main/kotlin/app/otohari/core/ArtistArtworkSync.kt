package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

data class ArtworkProgress(val checked: Int, val total: Int, val updated: Int)

class ArtworkSyncFailure(val reason: Reason) : IOException() {
    enum class Reason { Offline, Disabled, Changed, RepeatedPage, Running }
}

/** Refresh one image at a time using the same authenticated paths and cache keys as browsing. */
suspend fun DroppedNeedle.Session.syncArtistArtwork(
    cache: ViewedMedia,
    progress: (ArtworkProgress) -> Unit = {}
): ArtworkProgress {
    if (!cache.artistSync.tryLock()) throw ArtworkSyncFailure(ArtworkSyncFailure.Reason.Running)
    try {
        val revision = cache.artworkRevision() ?: throw ArtworkSyncFailure(ArtworkSyncFailure.Reason.Disabled)
        val job = currentCoroutineContext()
        suspend fun checkActive() {
            job.ensureActive()
            if (offlineOnly) throw ArtworkSyncFailure(ArtworkSyncFailure.Reason.Offline)
            if (viewedMedia !== cache || cache.artworkRevision() != revision)
                throw ArtworkSyncFailure(ArtworkSyncFailure.Reason.Changed)
        }

        var updated = 0
        suspend fun refresh(path: String): Boolean {
            checkActive()
            val ticket = cache.lookup(ViewedKind.Artwork, path, refreshRevision = revision)
                ?: throw ArtworkSyncFailure(ArtworkSyncFailure.Reason.Changed)
            val image = image(path, cache = false, refresh = true)
            checkActive()
            val permitted = { job.isActive && !offlineOnly && viewedMedia === cache }
            return when (image.status) {
                200 -> {
                    if (!ViewedKind.Artwork.accepts(image.bytes)) throw IOException()
                    if (cache.store(ticket, image.bytes, permitted)) updated++
                    true
                }
                404 -> { cache.store(ticket, null, permitted); false }
                202 -> false
                401 -> throw SessionExpired()
                else -> throw IOException()
            }
        }

        var after: String? = null
        val cursors = mutableSetOf<String>()
        val artists = mutableSetOf<String>()
        val portraits = mutableMapOf<String, Boolean>()
        var counts: ArtworkProgress
        do {
            checkActive()
            val params = buildMap {
                put("limit", "100")
                after?.let { put("after", it) }
            }
            val page = withContext(Dispatchers.Default) { read("library/artists", params = params) }
            checkActive()
            val rows = page.getJSONArray("items")
            if (rows.length() > 100) throw IOException()
            after = if (page.isNull("next")) null else (page.get("next") as String).ifEmpty { null }
            if (after != null) {
                if (after.length > 8192 || after.any(Char::isISOControl)) throw IOException()
                if (!cursors.add(after) || rows.length() == 0)
                    throw ArtworkSyncFailure(ArtworkSyncFailure.Reason.RepeatedPage)
            }
            val before = artists.size
            val total = page.optInt("total", 0).coerceAtLeast(before)
            counts = ArtworkProgress(before, total, updated)
            progress(counts)
            for (i in 0 until rows.length()) {
                job.ensureActive()
                val row = rows.getJSONObject(i)
                val id = identifier(row.get("id") as String)
                if (id.length > 512 || id.any(Char::isISOControl)) throw IOException()
                if (!artists.add(id)) continue
                val mbid = row.mbid("artist_mbid")
                val missing = row.optBoolean("art_missing")
                val found = mbid != null && !missing &&
                    portraits.getOrPut(mbid) { refresh("covers/artist/$mbid") }
                if (!found && (mbid != null || !missing)) refresh("library/artists/$id/artwork")
                checkActive()
                counts = ArtworkProgress(artists.size, total.coerceAtLeast(artists.size), updated)
                progress(counts)
            }
            if (artists.size == before && rows.length() > 0)
                throw ArtworkSyncFailure(ArtworkSyncFailure.Reason.RepeatedPage)
        } while (after != null)
        return counts
    } finally {
        cache.artistSync.unlock()
    }
}
