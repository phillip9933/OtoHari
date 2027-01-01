package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/** A listener-confirmed edit of a complete, mixed queue. Playback may tick while the prompt is open. */
class OfflineQueueReview private constructor(
    private val source: QueueSnapshot, private val generation: Long, private val occurrence: Long,
    val result: QueueSnapshot
) {
    val total get() = source.tracks.size

    fun confirm(current: QueueSnapshot, queueID: Long, token: Long, ids: Set<String>): QueueSnapshot? {
        if (generation != queueID || token != occurrence || current.copy(offsetMs = source.offsetMs) != source) return null
        return current.downloaded(ids)?.takeIf { it.copy(offsetMs = result.offsetMs) == result }
    }

    companion object {
        fun create(source: QueueSnapshot, queueID: Long, token: Long, ids: Set<String>): OfflineQueueReview? {
            if (source.station != null || source.next != null || source.windowStart != 0 || source.index !in source.tracks.indices ||
                source.tracks.size > QueueSnapshot.RESTORE_LIMIT) return null
            val result = source.downloaded(ids) ?: return null
            if (result.tracks.size == source.tracks.size) return null
            return OfflineQueueReview(source, queueID, token, result)
        }
    }
}

/** Only identifiers, display text and paging state. Never persist an authenticated MediaItem. */
data class QueueSnapshot(val tracks: List<Track>, val index: Int, val offsetMs: Long,
                         val repeatMode: Int, val next: Continuation?, val order: UpcomingOrder? = null,
                         val station: StationResume? = null, val savedID: java.util.UUID? = null,
                         val windowStart: Int = 0) {
    /** Freeze the loaded occurrences for a new local save. Leave live paging and recovery intact. */
    fun loadedCopy(): QueueSnapshot? {
        if (index !in tracks.indices || tracks.size > RESTORE_LIMIT) return null
        return copy(next = null, station = null, savedID = null, windowStart = 0)
    }

    /** Fill only the playing occurrence. Leave the source queue unchanged for pending edits and saves. */
    fun withPlaybackDuration(trackId: String, milliseconds: Long): QueueSnapshot {
        val track = tracks.getOrNull(index) ?: return this
        if (track.id != trackId || track.durationSeconds != null || milliseconds !in 1L..604800000L) return this
        return copy(tracks = tracks.toMutableList().apply { this[index] = track.copy(durationSeconds = milliseconds / 1000.0) })
    }

    // Keep the exact occurrence and offset or advance to the next download.
    // At the end, 1.8 saved queues resume at the last available occurrence.
    // Filtering a live queue instead wraps to the first remaining song.
    fun downloaded(ids: Set<String>, restoringSavedQueue: Boolean = false): QueueSnapshot? {
        val kept = tracks.indices.filter { tracks[it].id in ids }
        if (kept.isEmpty()) return null
        val resume = kept.indexOfFirst { it >= index }.takeIf { it >= 0 }
            ?: if (restoringSavedQueue) kept.lastIndex else 0
        return copy(tracks = kept.map { tracks[it] }, index = resume,
            offsetMs = if (kept[resume] == index) offsetMs else 0, next = null, order = order?.kept(kept)?.consumed(resume), station = null, savedID = null, windowStart = 0)
    }

    /** Start a saved queue at an exact occurrence. Reject a stale offline preview instead of silently streaming. */
    fun savedStart(hit: QueueHit, downloads: Set<String>? = null): QueueSnapshot? {
        if (windowStart != 0 || station != null || next != null || !hit.matches(tracks) ||
            downloads != null && tracks.any { it.id !in downloads }) return null
        return copy(index = hit.position, offsetMs = if (index == hit.position) offsetMs else 0,
            order = order?.consumed(hit.position))
    }

    private fun validate(named: Boolean) {
        require(windowStart in 0..1_000_000_000 && (windowStart == 0 || !named && station == null))
        require(order == null || order.valid(tracks.size))
        if (named) require(next == null && station == null && savedID == null)
        if (station != null) require(next == null && repeatMode == 0 && order == null)
        require(tracks.size <= (if (station == null) RESTORE_LIMIT else STATION_LIMIT))
        require(index in tracks.indices && offsetMs in 0..604800000L && repeatMode in 0..2)
        tracks.forEach {
            identifier(it.id)
            if (it.albumId.isNotEmpty()) identifier(it.albumId)
        }
        next?.let {
            require(it.cursor.length in 1..8192 && it.source?.catalogOnly != true)
            if (it.ownedAlbumOnly) require(it.source?.kind == Kind.Album)
            if (it.view != AlbumView.Mine) require(!it.favorites && !it.recent && it.source == null)
            if (it.serverOrder != null) require(!it.shuffle && !it.recent && it.source == null)
            it.account?.browseQuery(Destination.Tracks)
        }
    }

    // Keep every pending song. Long-running stations may discard old history for recovery only.
    fun recoveryBytes(): ByteArray {
        if (station == null || index !in tracks.indices) return encode()
        var history = minOf(index, STATION_LIMIT - (tracks.size - index))
        require(history >= 0)
        while (true) {
            val start = index - history
            val state = if (start == 0) this else copy(tracks = tracks.drop(start), index = history)
            try { return state.encode() }
            catch (e: SnapshotTooLarge) {
                if (history == 0) throw e
                history = minOf(history / 2, 500)
            }
        }
    }

    private class SnapshotTooLarge : IllegalArgumentException()

    fun encode(): ByteArray = encode(false)

    internal fun encode(named: Boolean): ByteArray {
        validate(named)
        val limit = if (station == null) MAX_BYTES else STATION_BYTES
        serialize(includeAudio = true).takeIf { it.size <= limit }?.let { return it }
        // An older full queue must still fit when we learn more about its files.
        // Drop only optional measurements before sacrificing station history.
        if (tracks.any { it.sourceAudio != null }) {
            serialize(includeAudio = false).takeIf { it.size <= limit }?.let { return it }
        }
        throw SnapshotTooLarge()
    }

    private fun serialize(includeAudio: Boolean): ByteArray {
        val rows = JSONArray()
        tracks.forEach {
            rows.put(JSONArray().put(it.id).put(it.title).put(it.artist).put(it.album).put(it.albumId).put(it.durationSeconds ?: 0.0)
                .apply {
                    // Append an optional library record after the existing disc number.
                    // Older readers ignore it, and older queues still decode without it.
                    val library = it.artistId != null || it.dateAdded != null || it.albumArtistId != null || it.albumArtistName != null ||
                        it.membership != null || it.year != null || it.format != null || it.playlistArt != null || (includeAudio && it.sourceAudio != null)
                    val numbered = library || it.trackNumber != null || it.discNumber != null
                    if (numbered || it.seed != null || it.loudness != Loudness()) put(it.loudness.json() ?: JSONObject.NULL)
                    if (numbered || it.seed != null) put(it.seed?.json() ?: JSONObject.NULL)
                    if (numbered) put(it.trackNumber ?: 0).put(it.discNumber ?: 0)
                    if (library) put(JSONObject().put("artist_id", it.artistId)
                        .put("date_added", it.dateAdded?.takeIf { date -> date.isFinite() && date > 0 })
                        .put("album_artist_id", it.albumArtistId).put("album_artist_name", it.albumArtistName)
                        .put("year", it.year).put("format", it.format).put("playlistArt", it.playlistArt)
                        .put("place", it.membership?.wire)
                        .also { row -> if (includeAudio) it.sourceAudio?.write(row) })
                })
        }
        val json = JSONObject().put("version", 1).put("tracks", rows).put("index", index)
            .put("offsetMs", offsetMs).put("repeatMode", repeatMode)
        if (windowStart > 0) json.put("windowStart", windowStart)
        savedID?.let { json.put("savedID", it.toString()) }
        station?.let { json.put("station", it.json()) }
        order?.let {
            json.put("order", JSONArray(it.ranks)).put("shuffled", it.shuffled)
        }
        next?.let {
            json.put("next", JSONObject().put("cursor", it.cursor).put("favorites", it.favorites)
                .put("recent", it.recent).put("source", Pins.encode(listOfNotNull(it.source)))
                .put("term", it.term).put("shuffle", it.shuffle).put("filter", it.filter.encode())
                .put("account", it.account?.snapshot()).put("serverOrder", it.serverOrder?.value)
                .put("consumed", it.extent?.consumed).put("total", it.extent?.total)
                .put("ownedAlbumOnly", it.ownedAlbumOnly.takeIf { enabled -> enabled })
                .put("view", it.view.takeUnless { view -> view == AlbumView.Mine }?.wire))
        }
        return json.toString().toByteArray()
    }

    companion object {
        const val RESTORE_LIMIT = 10_000
        const val MAX_BYTES = 8 * 1024 * 1024
        const val STATION_LIMIT = 5_000
        private const val STATION_BYTES = 2 * 1024 * 1024
        fun decode(bytes: ByteArray): QueueSnapshot? = decode(bytes, false)

        internal fun decode(bytes: ByteArray, named: Boolean): QueueSnapshot? = runCatching {
            require(bytes.size <= MAX_BYTES)
            val json = JSONObject(bytes.decodeToString())
            require(json.getInt("version") == 1)
            val rows = json.getJSONArray("tracks")
            require(rows.length() in 1..RESTORE_LIMIT)
            val tracks = List(rows.length()) { i ->
                val r = rows.getJSONArray(i)
                val library = r.optJSONObject(10)
                Track(r.getString(0), r.getString(1), r.getString(2), r.getString(3), r.getString(4),
                    r.optDouble(5, 0.0).takeIf { it > 0 && it <= 604800 }, r.optJSONObject(6).loudness(), r.optJSONObject(7).seed(),
                    r.optInt(8).takeIf { it > 0 }, r.optInt(9).takeIf { it > 0 },
                    library?.optionalID("artist_id"), library?.dateAdded(),
                    library?.optionalID("album_artist_id"), library?.albumArtistName(),
                    library?.releaseYear(), library?.sourceFormat(), library?.playlistArtKey(), library?.sourceAudio(), library?.place())
            }
            val next = if (!json.has("next")) null else json.getJSONObject("next").let {
                Continuation(it.getString("cursor"), it.getBoolean("favorites"), it.getBoolean("recent"),
                    Pins.decode(it.getString("source")).singleOrNull(), it.getString("term"), it.getBoolean("shuffle"),
                    if (it.has("filter")) TrackFilter.decode(it.getJSONObject("filter")) else TrackFilter(),
                    if (it.has("account")) AccountRules.parse(it.getJSONObject("account")) else null,
                    if (it.has("serverOrder")) ServerOrder.entries.single { order -> order.value == it.getString("serverOrder") } else null,
                    if (it.has("view")) AlbumView.entries.single { view -> view.wire == it.getString("view") } else AlbumView.Mine,
                    QueueExtent.restored(it.opt("consumed"), it.opt("total")),
                    it.has("ownedAlbumOnly") && it.getBoolean("ownedAlbumOnly"))
            }
            val order = if (!json.has("order")) null else json.getJSONArray("order").let { ranks ->
                require(ranks.length() == tracks.size)
                UpcomingOrder(json.getBoolean("shuffled"), List(ranks.length()) { ranks.getInt(it) })
            }
            val repeat = json.getInt("repeatMode")
            val station = if (next == null && repeat == 0 && order == null && !named)
                json.optJSONObject("station")?.let(StationResume::decode) else null
            if (station != null) require(bytes.size <= STATION_BYTES)
            val savedID = if (named) null else runCatching { java.util.UUID.fromString(json.getString("savedID")) }.getOrNull()
            QueueSnapshot(tracks, json.getInt("index"), json.getLong("offsetMs"), repeat, next, order, station, savedID,
                if (json.has("windowStart")) json.getLong("windowStart").also { require(it in 0L..1_000_000_000L) }.toInt() else 0)
                .also { it.validate(named) }
        }.getOrNull()
    }
}
