package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** Keep persisted keys independent of the display language. */
enum class GuestDJMode(private val titleKey: InterfaceLabel, private val hintKey: InterfaceLabel, val key: String) {
    Off(InterfaceLabel.QueueMixOff, InterfaceLabel.QueueMixOffHint, "off"),
    Twofer(InterfaceLabel.QueueMixPairs, InterfaceLabel.QueueMixPairsHint, "twofer"),
    Stretch(InterfaceLabel.QueueMixSounds, InterfaceLabel.QueueMixSoundsHint, "stretch"),
    DeepCuts(InterfaceLabel.QueueMixRare, InterfaceLabel.QueueMixRareHint, "deep_cuts"),
    ArtistMix(InterfaceLabel.QueueMixRelated, InterfaceLabel.QueueMixRelatedHint, "artist_mix"),
    OfflineLocal(InterfaceLabel.QueueMixDownloads, InterfaceLabel.QueueMixDownloadsHint, "offline_local"),
    Bridge(InterfaceLabel.QueueMixBridge, InterfaceLabel.QueueMixBridgeHint, "bridge"),
    Freeze(InterfaceLabel.QueueMixFreeze, InterfaceLabel.QueueMixFreezeHint, "freeze"),
    Scout(InterfaceLabel.QueueMixScout, InterfaceLabel.QueueMixScoutHint, "scout");

    fun label(language: AppLanguage): String = language[titleKey]
    fun description(language: AppLanguage): String = language[hintKey]
    val label: String get() = label(AppLanguage.en)
    val description: String get() = description(AppLanguage.en)

    val serverOnly: Boolean get() = this == Bridge || this == Freeze || this == Scout
    val serverMode: String? get() = when (this) {
        DeepCuts -> "deep_cut"
        ArtistMix -> "lineage"
        Bridge, Freeze, Scout -> key
        else -> null
    }

    fun allowsBoundary(current: Track, next: Track?, shuffled: Boolean = false): Boolean {
        if (next != null && current.continuesAlbum(next, shuffled)) return false
        if (serverMode == null) return true
        if (next == null) return this != Bridge
        if (current.albumId.isBlank() || next.albumId.isBlank()) return this != Bridge
        return current.albumId != next.albumId
    }


    val active: Boolean get() = this != Off
    val requiresNetwork: Boolean get() = this != Off && this != OfflineLocal

    companion object {
        private val byKey = entries.associateBy { it.key }
        fun restore(key: String?): GuestDJMode = key?.let(byKey::get) ?: Off
    }
}

/**
 * Capture before reading candidates and compare again before inserting. A seek can
 * revisit the same song, and a queue edit need not change the playing occurrence.
 */
@ConsistentCopyVisibility
data class GuestDJBoundary private constructor(
    val mode: GuestDJMode, val queueID: Long, val occurrence: Long, val index: Int,
    private val current: String, private val next: String?, private val shuffled: Boolean,
    private val repeatMode: Int, val offlineOnly: Boolean
) {
    companion object {
        fun capture(mode: GuestDJMode, queueID: Long, occurrence: Long, queue: List<Track>,
                    index: Int, order: UpcomingOrder, injected: Set<String>, repeatMode: Int,
                    canPageForward: Boolean, offlineOnly: Boolean): GuestDJBoundary? {
            if (!mode.active || repeatMode == 1 || queue.size >= QueueSnapshot.RESTORE_LIMIT ||
                !order.allowsMixAfter(index, queue.size)) return null
            val song = queue[index]
            val following = queue.getOrNull(index + 1)
            if (song.id in injected || following == null && canPageForward) return null
            if (following != null && (following.id in injected || following.id == song.id ||
                song.continuesAlbum(following, order.shuffled))) return null
            return GuestDJBoundary(mode, queueID, occurrence, index, song.id, following?.id,
                order.shuffled, repeatMode, offlineOnly)
        }
    }

    // A page or an edit further down the queue can add the same recording under a different file ID.
    fun available(planned: List<Track>, queue: List<Track>): List<Track> =
        QueueSuggestions(planned).available(queue).take((QueueSnapshot.RESTORE_LIMIT - queue.size).coerceAtLeast(0))
}

/**
 * Track candidate annotated with optional server/local stats for Guest DJ ranking.
 */
data class GuestDJCandidate(
    val track: Track,
    val playCount: Int? = null,
    val rating: Int? = null,
    val favorited: Boolean = false,
    val relatedArtistRank: Int? = null,
    val similarityRank: Int? = null
)

/**
 * Candidate pools collected either from DroppedNeedle endpoints or [DownloadedLibrary].
 */
data class GuestDJPool(
    val similarTracks: List<Track> = emptyList(),
    val sameArtistTracks: List<GuestDJCandidate> = emptyList(),
    val relatedArtistTracks: List<GuestDJCandidate> = emptyList(),
    val genreTracks: List<GuestDJCandidate> = emptyList(),
    val downloadedLibrary: DownloadedLibrary? = null,
    val localCachedTracks: List<Track> = emptyList()
)

/**
 * Immutable planning context for a single track-advance queue-shaping decision.
 */
data class GuestDJContext(
    val mode: GuestDJMode,
    val currentTrack: Track,
    val upcomingQueue: List<Track> = emptyList(),
    val recentTrackIds: Set<String> = emptySet(),
    val injectedTrackIds: Set<String> = emptySet(),
    val currentWasInjected: Boolean = false,
    val nextWasInjected: Boolean = false,
    val streakCount: Int = 0
)

private val djSpaces = Regex("[\\p{Z}\\s]+")
private fun String.normalDjName(): String =
    Normalizer.normalize(this, Normalizer.Form.NFKC).trim().replace(djSpaces, " ").lowercase()

/**
 * Pure, deterministic planner that chooses the next Guest DJ track(s) to insert
 * immediately after [GuestDJContext.currentTrack] while strictly avoiding duplicates and loops.
 */
object GuestDJPlanner {

    fun plan(context: GuestDJContext, pool: GuestDJPool): List<Track> {
        if (!context.mode.active) return emptyList()
        if (context.currentWasInjected || context.nextWasInjected) return emptyList()

        val excluded = HashSet<String>(
            1 + context.upcomingQueue.size + context.recentTrackIds.size + context.injectedTrackIds.size
        ).apply {
            add(context.currentTrack.id)
            for (track in context.upcomingQueue) add(track.id)
            addAll(context.recentTrackIds)
            addAll(context.injectedTrackIds)
        }

        return when (context.mode) {
            GuestDJMode.Off, GuestDJMode.Bridge, GuestDJMode.Freeze, GuestDJMode.Scout -> emptyList()
            GuestDJMode.Twofer -> planTwofer(context.currentTrack, pool, excluded)
            GuestDJMode.Stretch -> planStretch(context.currentTrack, pool, excluded)
            GuestDJMode.DeepCuts -> planDeepCuts(context.currentTrack, pool, excluded)
            GuestDJMode.ArtistMix -> planArtistMix(context, pool, excluded)
            GuestDJMode.OfflineLocal -> planOfflineLocal(context.currentTrack, pool, excluded)
        }
    }

    private fun planTwofer(current: Track, pool: GuestDJPool, excluded: Set<String>): List<Track> {
        val candidates = (pool.sameArtistTracks.map { it.track } + localTracks(pool))
            .asSequence()
            .filter { it.id !in excluded && sameArtist(it, current) }
            .distinctBy { it.id }
            .sortedBy { if (sameAlbum(it, current)) 1 else 0 }
            .toList()
        return candidates.take(1)
    }

    private fun planStretch(current: Track, pool: GuestDJPool, excluded: Set<String>): List<Track> {
        val online = pool.similarTracks
            .asSequence()
            .filter { it.id !in excluded }
            .distinctBy { it.id }
            .take(2)
            .toList()
        if (online.isNotEmpty()) return online

        // Offline fallback when no similarity results are available.
        return localTracks(pool)
            .asSequence()
            .filter { it.id !in excluded }
            .distinctBy { it.id }
            .sortedWith(
                compareBy<Track>(
                    { if (sameGenre(it, current) && !sameArtist(it, current)) 0 else if (sameGenre(it, current)) 1 else 2 },
                    { if (sameArtist(it, current)) 1 else 0 },
                    { it.artist.normalDjName() },
                    { it.album.normalDjName() },
                    { it.id }
                )
            )
            .take(2)
            .toList()
    }

    private fun planDeepCuts(current: Track, pool: GuestDJPool, excluded: Set<String>): List<Track> {
        val local = localCandidates(pool)
        val merged = linkedMapOf<String, GuestDJCandidate>()
        for (candidate in pool.sameArtistTracks + pool.genreTracks + local) {
            val track = candidate.track
            if (track.id in excluded) continue
            if (!sameArtist(track, current) && !sameGenre(track, current)) continue
            val existing = merged[track.id]
            if (existing == null) {
                merged[track.id] = candidate
            } else {
                merged[track.id] = existing.copy(
                    playCount = existing.playCount ?: candidate.playCount,
                    rating = existing.rating ?: candidate.rating,
                    favorited = existing.favorited || candidate.favorited
                )
            }
        }
        return merged.values
            .sortedWith(
                compareBy<GuestDJCandidate>(
                    { if (it.favorited) 1 else 0 },
                    { it.rating ?: 0 },
                    { it.playCount ?: 0 },
                    { if (it.track.album.isNotBlank()) 0 else 1 },
                    { if (sameArtist(it.track, current)) 0 else 1 },
                    { if (sameAlbum(it.track, current)) 1 else 0 },
                    { it.track.album.normalDjName() },
                    { it.track.discNumber ?: 1 },
                    { it.track.trackNumber ?: Int.MAX_VALUE },
                    { it.track.id }
                )
            )
            .take(1)
            .map { it.track }
    }

    private fun planArtistMix(context: GuestDJContext, pool: GuestDJPool, excluded: Set<String>): List<Track> {
        val current = context.currentTrack
        val local = localCandidates(pool)

        val sameArtist = (pool.sameArtistTracks + local.filter { sameArtist(it.track, current) })
            .asSequence()
            .filter { it.track.id !in excluded && sameArtist(it.track, current) }
            .distinctBy { it.track.id }
            .sortedWith(
                compareBy<GuestDJCandidate>(
                    { if (sameAlbum(it.track, current)) 1 else 0 },
                    { it.track.album.normalDjName() },
                    { it.track.id }
                )
            )
            .map { it.track }
            .toList()

        val onlineRelated = pool.relatedArtistTracks
            .asSequence()
            .filter { it.track.id !in excluded && !sameArtist(it.track, current) }
            .distinctBy { it.track.id }
            .sortedWith(
                compareBy<GuestDJCandidate>(
                    { it.relatedArtistRank ?: Int.MAX_VALUE },
                    { it.similarityRank ?: Int.MAX_VALUE },
                    { it.track.artist.normalDjName() },
                    { it.track.id }
                )
            )
            .map { it.track }
            .toList()

        val related = if (onlineRelated.isNotEmpty()) onlineRelated else {
            local.asSequence()
                .map { it.track }
                .filter { it.id !in excluded && !sameArtist(it, current) && sameGenre(it, current) }
                .distinctBy { it.id }
                .sortedWith(compareBy({ it.artist.normalDjName() }, { it.album.normalDjName() }, { it.id }))
                .toList()
        }

        val firstSame = sameArtist.firstOrNull()
        val firstRelated = related.firstOrNull()
        val blended = buildList {
            if (context.streakCount % 2 == 0) {
                firstRelated?.let(::add)
                firstSame?.let(::add)
            } else {
                firstSame?.let(::add)
                firstRelated?.let(::add)
            }
            if (size < 2) {
                val extras = (related + sameArtist).filter { candidate ->
                    none { existing -> existing.id == candidate.id }
                }
                for (extra in extras) {
                    if (size >= 2) break
                    if (size == 1 && firstRelated != null && sameArtist(extra, first())) continue
                    add(extra)
                }
            }
        }
        return blended.distinctBy { it.id }.take(2)
    }

    private class OfflineChoice(
        val track: Track, val recent: Boolean, val affinity: Int, val preference: Int,
        val sameAlbum: Boolean, val artist: String, val album: String
    )

    private val offlineOrder = compareBy<OfflineChoice>(
        { it.recent }, { it.affinity }, { it.preference }, { it.sameAlbum },
        { it.artist }, { it.album }, { it.track.discNumber ?: 1 },
        { it.track.trackNumber ?: Int.MAX_VALUE }, { it.track.id }
    )

    private fun planOfflineLocal(current: Track, pool: GuestDJPool, excluded: Set<String>): List<Track> {
        val library = pool.downloadedLibrary
        val recent = library?.recentPlays?.mapTo(hashSetOf()) { it.id }.orEmpty()
        val feedback = library?.feedback
        // Cache normalized credits within this selection only. Preserve first-copy precedence.
        val names = mutableMapOf<String, String>()
        fun key(text: String) = names.getOrPut(text) { text.normalDjName() }
        val genre = key(current.seed?.genre.orEmpty())
        val artistID = current.artistId?.trim().orEmpty()
        val albumID = current.albumId.trim()
        val candidates = library?.saved.orEmpty().asSequence() + pool.localCachedTracks.asSequence()
        val best = candidates.filterNot { it.id in excluded }.distinctBy { it.id }.map { track ->
            val artist = key(track.artist)
            val album = key(track.album)
            val id = track.artistId?.trim().orEmpty()
            val albumId = track.albumId.trim()
            val sameArtist = if (id.isNotEmpty() && artistID.isNotEmpty()) id == artistID
                else artist.isNotEmpty() && artist == key(current.artist)
            val sameAlbum = if (albumId.isNotEmpty() && albumID.isNotEmpty()) albumId == albumID
                else sameArtist && album.isNotEmpty() && album == key(current.album)
            val affinity = when {
                sameArtist -> 1
                genre.isNotEmpty() && key(track.seed?.genre.orEmpty()) == genre -> 0
                else -> 2
            }
            val preference = when {
                feedback?.get(track.id, FeedbackField.Favorite)?.value == 1 -> 0
                (feedback?.get(track.id, FeedbackField.Rating)?.value ?: 0) >= 4 -> 1
                else -> 2
            }
            OfflineChoice(track, track.id in recent, affinity, preference, sameAlbum, artist, album)
        }.minWithOrNull(offlineOrder)
        return listOfNotNull(best?.track)
    }

    private fun localTracks(pool: GuestDJPool): List<Track> =
        pool.downloadedLibrary?.saved.orEmpty() + pool.localCachedTracks

    private fun localCandidates(pool: GuestDJPool): List<GuestDJCandidate> {
        val library = pool.downloadedLibrary
        val feedback = library?.feedback
        val recentCounts = mutableMapOf<String, Int>()
        library?.recentPlays?.forEachIndexed { index, track ->
            recentCounts.putIfAbsent(track.id, maxOf(1, library.recentPlays.size - index))
        }
        return localTracks(pool).distinctBy { it.id }.map { track ->
            GuestDJCandidate(
                track = track,
                playCount = recentCounts[track.id] ?: 0,
                rating = feedback?.get(track.id, FeedbackField.Rating)?.value,
                favorited = feedback?.get(track.id, FeedbackField.Favorite)?.value == 1
            )
        }
    }

    internal fun sameArtist(a: Track, b: Track): Boolean {
        val aId = a.artistId?.trim()?.takeIf { it.isNotEmpty() }
        val bId = b.artistId?.trim()?.takeIf { it.isNotEmpty() }
        if (aId != null && bId != null) return aId == bId
        val aName = a.artist.normalDjName()
        val bName = b.artist.normalDjName()
        return aName.isNotEmpty() && aName == bName
    }

    internal fun sameAlbum(a: Track, b: Track): Boolean {
        val aId = a.albumId.trim()
        val bId = b.albumId.trim()
        if (aId.isNotEmpty() && bId.isNotEmpty()) return aId == bId
        val aAlbum = a.album.normalDjName()
        val bAlbum = b.album.normalDjName()
        return aAlbum.isNotEmpty() && aAlbum == bAlbum && sameArtist(a, b)
    }

    internal fun sameGenre(a: Track, b: Track): Boolean {
        val aGenre = a.seed?.genre?.normalDjName().orEmpty()
        val bGenre = b.seed?.genre?.normalDjName().orEmpty()
        return aGenre.isNotEmpty() && aGenre == bGenre
    }
}

/**
 * Loads Guest DJ candidate pools from DroppedNeedle APIs or local [DownloadedLibrary].
 * Guarantees zero network requests for [GuestDJMode.OfflineLocal] and when [DroppedNeedle.Session.offlineOnly] is true.
 */
object GuestDJSource {

    /** Null means use the legacy planner. An empty server selection is authoritative,
     * even when DN excluded every match because of private skips or playback rights. */
    suspend fun serverPicks(
        session: DroppedNeedle.Session, mode: GuestDJMode, current: Track, next: Track?,
        anchor: String?, excluded: List<String>
    ): List<Track>? {
        val wire = mode.serverMode ?: return null
        if (session.offlineOnly || !mode.allowsBoundary(current, next)) return emptyList()
        val scout = mode == GuestDJMode.Scout
        if (scout && session.libraryAccess?.restricted != false) return emptyList()
        val limit = if (mode == GuestDJMode.Bridge) 3 else 1
        val body = JSONObject()
            .put("mode", wire)
            .put("current_track_id", identifier(current.id))
            .put("view", if (scout) "server" else "mine")
            .put("include_previews", false)
            .put("limit", limit)
            .put("exclude_track_ids", JSONArray(excluded.asSequence().distinct().take(200).toList()))
        if (mode == GuestDJMode.Freeze) body.put("anchor_track_id", identifier(anchor ?: current.id))
        if (mode == GuestDJMode.Bridge) body.put("next_track_id", identifier(requireNotNull(next).id))
        val reply = session.mutate("POST", listOf("sound", "dj", "picks"), body)
        if (reply.status == 404 || reply.status == 405) return null
        if (reply.status != 200 || session.offlineOnly) return emptyList()
        val result = reply.json()
        if (result.opt("mode") != wire) return emptyList()
        val rows = result.optJSONArray("picks") ?: return emptyList()
        val seen = excluded.toMutableSet()
        seen.add(current.id)
        next?.let { seen.add(it.id) }
        anchor?.let { seen.add(it) }
        val picks = mutableListOf<Track>()
        for (index in 0 until rows.length()) {
            val pick = rows.optJSONObject(index) ?: continue
            val row = pick.optJSONObject("track") ?: continue
            if (scout) {
                if (pick.opt("kind") != "server_track" || row.opt("place") != "on_server" ||
                    session.libraryAccess?.restricted != false) continue
            } else if (pick.opt("kind") != "local" || row.opt("place") != "yours") continue
            val track = playableSoundTrack(row) ?: continue
            if (seen.add(track.id)) picks.add(track)
            if (picks.size == limit) break
        }
        return picks
    }

    suspend fun loadPool(
        session: DroppedNeedle.Session,
        mode: GuestDJMode,
        current: Track,
        downloads: DownloadedLibrary?,
        localCachedTracks: List<Track> = emptyList()
    ): GuestDJPool {
        if (!mode.active) return GuestDJPool()
        if (mode == GuestDJMode.OfflineLocal || session.offlineOnly) {
            return GuestDJPool(downloadedLibrary = downloads, localCachedTracks = localCachedTracks)
        }

        return when (mode) {
            GuestDJMode.Off, GuestDJMode.OfflineLocal, GuestDJMode.Bridge, GuestDJMode.Freeze, GuestDJMode.Scout ->
                GuestDJPool(downloadedLibrary = downloads, localCachedTracks = localCachedTracks)

            GuestDJMode.Twofer -> {
                val artistTracks = fetchArtistTracks(session, current, limit = 25, shuffle = true, includeStats = false)
                GuestDJPool(
                    sameArtistTracks = artistTracks,
                    downloadedLibrary = downloads,
                    localCachedTracks = localCachedTracks
                )
            }

            GuestDJMode.Stretch -> {
                val similar = safeCall { session.similar(current.id, limit = 25, allowMissing = true) }.orEmpty()
                GuestDJPool(
                    similarTracks = similar,
                    downloadedLibrary = downloads,
                    localCachedTracks = localCachedTracks
                )
            }

            GuestDJMode.DeepCuts -> {
                val artistTracks = fetchArtistTracks(session, current, limit = 40, shuffle = false, includeStats = true)
                val genreName = current.seed?.genre?.trim()?.takeIf { it.isNotEmpty() }
                val genreTracks = if (genreName != null) {
                    fetchTracksWithStats(session, Pin(Kind.Genre, genreName, genreName), limit = 30)
                } else {
                    emptyList()
                }
                GuestDJPool(
                    sameArtistTracks = artistTracks,
                    genreTracks = genreTracks,
                    downloadedLibrary = downloads,
                    localCachedTracks = localCachedTracks
                )
            }

            GuestDJMode.ArtistMix -> {
                val artistTracks = fetchArtistTracks(session, current, limit = 20, shuffle = true, includeStats = false)
                val relatedTracks = fetchRelatedArtistTracks(session, current)
                GuestDJPool(
                    sameArtistTracks = artistTracks,
                    relatedArtistTracks = relatedTracks,
                    downloadedLibrary = downloads,
                    localCachedTracks = localCachedTracks
                )
            }
        }
    }

    private suspend fun fetchArtistTracks(
        session: DroppedNeedle.Session,
        current: Track,
        limit: Int,
        shuffle: Boolean,
        includeStats: Boolean
    ): List<GuestDJCandidate> {
        val artistId = current.artistId?.trim()?.takeIf { it.isNotEmpty() }
        val source = artistId?.let { runCatching { identifier(it) }.getOrNull() }?.let {
            Pin(Kind.Artist, it, current.artist)
        }
        return if (source != null) {
            fetchTracksWithStats(session, source, limit = limit, shuffle = shuffle, includeStats = includeStats)
        } else {
            val term = current.artist.trim().take(96)
            if (term.isEmpty()) return emptyList()
            val page = safeCall {
                session.tracks(false, term = term, shuffle = shuffle, limit = limit, includePlayStats = includeStats)
            } ?: return emptyList()
            val matching = page.tracks.filter { GuestDJPlanner.sameArtist(it, current) }
            annotateCandidates(session, matching, page.playStats, includeStats)
        }
    }

    private suspend fun fetchTracksWithStats(
        session: DroppedNeedle.Session,
        source: Pin,
        limit: Int,
        shuffle: Boolean = false,
        includeStats: Boolean = true
    ): List<GuestDJCandidate> {
        val page = safeCall {
            session.tracks(false, source = source, shuffle = shuffle, limit = limit, includePlayStats = includeStats)
        } ?: return emptyList()
        return annotateCandidates(session, page.tracks, page.playStats, includeStats)
    }

    private suspend fun annotateCandidates(
        session: DroppedNeedle.Session,
        tracks: List<Track>,
        playStats: JSONObject?,
        includeRatings: Boolean
    ): List<GuestDJCandidate> {
        if (tracks.isEmpty()) return emptyList()
        val ratings = if (includeRatings) {
            safeCall { session.ratings(tracks) }.orEmpty()
        } else {
            emptyMap()
        }
        return tracks.map { track ->
            val stat = playStats?.optJSONObject(track.id)
            val plays = (stat?.opt("play_count") as? Number)?.toInt()
            GuestDJCandidate(
                track = track,
                playCount = plays,
                rating = ratings[track.id]
            )
        }
    }

    private suspend fun fetchRelatedArtistTracks(
        session: DroppedNeedle.Session,
        current: Track
    ): List<GuestDJCandidate> {
        val artistMbid = current.seed?.artist?.takeIf { it.matches(mbid) }
            ?: current.artistId?.trim()?.takeIf { it.isNotEmpty() }?.let { localId ->
                safeCall { session.read("library/artists", identifier(localId)).mbid("artist_mbid") }
            }
        if (artistMbid != null) {
            val data = safeCall { session.read("artists/$artistMbid/similar", params = mapOf("count" to "8")) }
            val relatedRows = data?.optJSONArray("similar_artists")?.objects().orEmpty()
            val results = mutableListOf<GuestDJCandidate>()
            var artistRank = 0
            for (row in relatedRows) {
                currentCoroutineContext().ensureActive()
                val localId = row.optString("local_id").trim()
                val name = row.optString("name").trim()
                if (localId.isEmpty() || name.isEmpty() || runCatching { identifier(localId) }.isFailure) continue
                if (localId == current.artistId) continue
                val seed = row.mbid("musicbrainz_id")?.let { RadioSeed(it, null, null, null) }
                val pin = Pin(Kind.Artist, localId, name, seed = seed)
                val page = safeCall { session.tracks(false, source = pin, shuffle = true, limit = 10) } ?: continue
                page.tracks.forEach { track ->
                    results += GuestDJCandidate(track = track, relatedArtistRank = artistRank)
                }
                artistRank++
                if (artistRank >= 3) break
            }
            if (results.isNotEmpty()) return results
        }
        // Fallback to sonic similarity filtered to other artists if no MusicBrainz similar-artist links exist.
        val similar = safeCall { session.similar(current.id, limit = 20, allowMissing = true) }.orEmpty()
        return similar.filterNot { GuestDJPlanner.sameArtist(it, current) }
            .mapIndexed { index, track -> GuestDJCandidate(track = track, similarityRank = index) }
    }

    private suspend inline fun <T> safeCall(crossinline block: suspend () -> T): T? {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionExpired) {
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }
}
