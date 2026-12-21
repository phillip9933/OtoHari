package app.otohari.core

import java.text.Normalizer
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Recommendations can be unowned, even when shown next to a library station. */
class DiscoverGuide internal constructor(
    val title: String, val items: List<ExploreItem>, val station: Pin? = null,
    val notice: String = "",
    val block: DiscoverBlock = DiscoverBlock.Suggestions,
    internal val localOnly: Boolean = false,
    internal val deckId: String? = null,
    val genre: Pin? = null
) {
    // Keep a genre in the browse list, even when it can also seed a station.
    val playbackStation get() = station ?: genre?.libraryRadio
    val canRefreshDeck get() = block == DiscoverBlock.Deck && !deckId.isNullOrBlank()
    val releases get() = block == DiscoverBlock.Releases
    val hint: String get() = items.take(3).joinToString(" · ") { it.title }.ifEmpty { notice.ifEmpty { "Browse releases" } }
}

// Only the station preview groups recommendations. Keep the source shelf, ranked
// charts and playable queue in server order. Song occurrences may share a title.
internal fun DiscoverGuide.previewPage(): ExplorePage {
    if (station == null) return ExplorePage(items, null, notice)
    val albums = mutableListOf<ExploreItem>()
    val songs = mutableListOf<ExploreItem>()
    val artists = mutableListOf<ExploreItem>()
    val genres = mutableListOf<ExploreItem>()
    val other = mutableListOf<ExploreItem>()
    val seen = mutableSetOf<String>()
    for (row in items) {
        val album = row.album
        when {
            album != null -> {
                val key = album.albumID?.let { "album:$it" } ?: album.group?.let { "group:$it" }
                if (key == null) other.add(row) else if (seen.add(key)) albums.add(row)
            }
            row.local?.kind == Kind.Genre -> genres.add(row)
            row.artist != null || row.local?.kind == Kind.Artist -> {
                val key = row.artist?.let { "artist:" + it.id } ?: "local:" + row.local?.id
                if (seen.add(key)) artists.add(row)
            }
            row.song != null || row.trackPreview != null || row.local?.kind == Kind.Album -> songs.add(row)
            else -> other.add(row)
        }
    }
    val ordered = mutableListOf<ExploreItem>()
    val headings = mutableMapOf<Int, InterfaceLabel>()
    fun section(label: InterfaceLabel, rows: List<ExploreItem>) {
        if (rows.isEmpty()) return
        headings[ordered.size] = label
        ordered.addAll(rows)
    }
    section(InterfaceLabel.NavAlbums, albums)
    section(InterfaceLabel.NavTracks, songs)
    section(InterfaceLabel.NavArtists, artists)
    section(InterfaceLabel.NavGenres, genres)
    section(InterfaceLabel.StationOther, other)
    return ExplorePage(ordered, null, notice, stationHeadings = headings)
}

private fun JSONObject.label(key: String) = (opt(key) as? String)?.trim().orEmpty()
private fun info(vararg parts: String) = parts.filter { it.isNotBlank() }.distinct().joinToString(" · ")

private fun JSONObject.suggestedAlbum(origin: RecommendationOrigin? = null): ExploreItem? {
    val album = optJSONObject("album") ?: return null
    val held = optJSONArray("held").objects().map { it.label("title") }.filter(String::isNotEmpty).take(3)
    val context = if (held.isEmpty()) "" else "You have " + held.joinToString(", ")
    val note = info(album.label("release_date"), label("secondary_kind"), label("reason"), label("line"), context)
    val reasons = if (origin == RecommendationOrigin.TopPicks)
        optJSONArray("reasons")?.let { list -> (0 until minOf(3, list.length())).mapNotNull { list.opt(it) as? String } }
            .orEmpty().joinToString(" · ") else ""
    val match = (opt("match_pct") as? Number)?.toDouble()
        ?.takeIf { origin == RecommendationOrigin.TopPicks && it in 0.0..100.0 && it % 1.0 == 0.0 }
        ?.toInt()
    return album.exploreItem(ExploreSection.Popular, info(note, reasons), origin, match)
}

private fun JSONObject.suggestedTrack(source: String = "", localChart: Boolean = false, weekly: Boolean = false): ExploreItem? {
    val title = label("title").ifBlank { return null }
    val artist = label("artist_name")
    val album = label("album_name")
    // A recording MBID is never a streaming ID. A local chart can link to its album.
    val pin = if (source == "local" && localChart && album.isNotEmpty()) (opt("local_album_id") as? String)?.let {
        runCatching { Pin(Kind.Album, identifier(it), album, artist) }.getOrNull()
    } else null
    val sample = if (pin == null && artist.isNotEmpty()) CatalogItem(CatalogKind.Track, title, artist, album, false) else null
    val id = if (weekly) "recording_mbid" else "musicbrainz_id"
    val recording = mbid(id)
    // DN TrackRef and WeeklyTrack often omit both a local album link and a recording ID.
    // Never reinterpret a malformed ID as an invitation to guess by name.
    val known = source in listOf("", "local", "library", "listenbrainz", "jellyfin", "musicbrainz")
    val untagged = isNull(id) || opt(id) == ""
    val song = if (known && (recording != null || untagged && artist.isNotEmpty()))
        GuideSong(artist, album, recording, mbid("release_group_mbid"), mbid(if (weekly) "artist_mbid" else "artist_id"))
        else null
    return ExploreItem(title, info(artist, album), local = pin, trackPreview = sample, song = song).also {
        it.songArt = CollectionArt.songKey(label("cover_url"))
    }
}

private fun chartItems(row: JSONObject): List<ExploreItem> {
    return row.optJSONArray("items").objects().mapNotNull { item ->
        when (item.label("kind")) {
            "album" -> item.exploreItem(ExploreSection.Popular)
            "artist" -> item.exploreItem(ExploreSection.Trending)
            "track" -> item.suggestedTrack(row.label("source"), row.label("type") == "tracks")
            "genre" -> item.label("name").takeIf { it.isNotEmpty() }?.let { ExploreItem(it, "Genre", local = Pin(Kind.Genre, it, it)) }
            else -> null
        }
    }
}

internal fun discoverGuides(document: JSONObject, includeLocal: Boolean = false): List<DiscoverGuide> = buildList {
    var source = DiscoverBlock.Suggestions
    fun chart(row: JSONObject?, fallback: String = "") {
        if (row == null) return
        val station = row.stationPin()
        val title = station?.title ?: row.label("title").ifBlank { fallback.ifBlank { "Recommendations" } }
        val items = chartItems(row)
        val notice = row.label("fallback_message")
        val localOnly = station == null && notice.isEmpty() &&
            items.none { it.canPlay || (it.local == null && it.album?.owned != true) }
        if (!localOnly || ((includeLocal || source.recommendation != null) && items.isNotEmpty()))
            add(DiscoverGuide(title, items, station, notice, source, localOnly))
    }
    for (section in document.optJSONArray("sections").objects()) {
        // A library milestone is never a catalog suggestion, even when its album is unavailable.
        if (section.label("key") == HomeShelf.Anniversaries.key) continue
        val content = section.optJSONObject("content") ?: continue
        source = DiscoverBlock.entries.firstOrNull { it.key == section.label("key") && it.recommendation != null }
            ?: DiscoverBlock.Suggestions
        fun albums(title: String, rows: List<JSONObject>, block: DiscoverBlock = source) {
            val releases = block == DiscoverBlock.Releases
            val origin = RecommendationOrigin.TopPicks.takeIf { block == DiscoverBlock.TopPicks && content.label("shape") == "picks" }
            val items = rows.mapNotNull { it.suggestedAlbum(origin) }
            if (items.isNotEmpty() || releases) add(DiscoverGuide(title, items, block = block))
        }
        when (content.label("shape")) {
            "shelf" -> chart(content.optJSONObject("shelf"))
            "shelves" -> content.optJSONArray("shelves").objects().forEach { chart(it) }
            "because" -> content.optJSONArray("entries").objects().forEach { chart(it.optJSONObject("section"), it.label("seed_artist")) }
            "new_releases" -> albums("New from your artists", content.optJSONObject("new_releases")?.optJSONArray("releases").objects(), DiscoverBlock.Releases)
            "gaps" -> albums("Gaps in artists you collect", content.optJSONArray("gaps").objects(), DiscoverBlock.Gaps)
            "picks" -> content.optJSONObject("picks")?.let { albums(it.label("title").ifBlank { "Top picks" }, it.optJSONArray("items").objects()) }
            "own_shelves" -> content.optJSONObject("own_shelves")?.let {
                albums("Played a lot, not lately", it.optJSONArray("played_a_lot").objects())
                albums("Asked for and never played", it.optJSONArray("never_played").objects())
            }
            "weekly" -> content.optJSONObject("weekly")?.let { weekly ->
                val tracks = weekly.optJSONArray("tracks").objects().mapNotNull { it.suggestedTrack(weekly = true) }
                if (tracks.isNotEmpty()) add(DiscoverGuide(weekly.label("title").ifBlank { "Weekly exploration" }, tracks, block = source))
            }
        }
    }
}

// As in 1.8, keep similar listeners first and reserve the first three picks for the headline.
internal suspend fun DroppedNeedle.Session.withLounge(document: JSONObject, guides: List<DiscoverGuide>): List<DiscoverGuide> {
    val sections = document.optJSONArray("sections").objects()
    val picks = sections.singleOrNull { it.label("key") == DiscoverBlock.TopPicks.key }?.optJSONObject("content")
        ?.takeIf { it.label("shape") == "picks" }?.optJSONObject("picks")?.optJSONArray("items") ?: return guides
    if (picks.length() <= 3 || document.opt("refreshing") == true) return guides
    val key = DiscoverBlock.Lounge.key
    val prior = guides.firstOrNull { it.block == DiscoverBlock.Lounge }
    if (prior == null) {
        // A failed/unsupported section is not an invitation to replace it.
        if (sections.any { it.label("key") == key } ||
            document.optJSONArray("section_states").objects().any { it.label("key") == key && it.label("state") != "ready" })
            return guides
    } else if (prior.station != null || prior.notice.isNotEmpty() || prior.items.any { it.album == null }) return guides

    val groups = mutableSetOf<String>()
    val ids = mutableSetOf<String>()
    val merged = mutableListOf<ExploreItem>()
    fun add(item: ExploreItem) {
        val album = item.album ?: return
        val group = album.group
        val id = album.albumID
        if (group == null && id == null || group in groups || id in ids) return
        if (group != null) groups.add(group)
        if (id != null) ids.add(id)
        merged.add(item)
    }
    for (item in prior?.items.orEmpty().take(15)) add(item)
    for (i in 3 until picks.length()) {
        if (merged.size == 15) break
        picks.optJSONObject(i)?.suggestedAlbum()?.let(::add)
    }
    if (merged.isEmpty() || prior == null && boardDefaults()?.loungeEligible != true) return guides
    val row = DiscoverGuide(prior?.title ?: HomeShelf.Lounge.title, merged, block = DiscoverBlock.Lounge)
    return if (prior == null) guides + row else guides.map { if (it === prior) row else it }
}

// Legacy DN advertises a separate album deck. A failed deck must leave other rows usable.
internal suspend fun DroppedNeedle.Session.boardGuides(document: JSONObject, includeDeck: Boolean): List<DiscoverGuide> {
    val rows = discoverGuides(document)
    if (!includeDeck || rows.any { it.block == DiscoverBlock.Deck }) return rows
    val title = HomeShelf.Deck.title
    fun message(text: String) = rows + DiscoverGuide(title, emptyList(), notice = text, block = DiscoverBlock.Deck)
    if (document.has("weekly_set_enabled") || document.opt("discover_queue_enabled") !is Boolean)
        return message("Discover queue isn’t available on this server. Try This week.")
    if (document.opt("discover_queue_enabled") != true) return message("Discover queue is disabled in DroppedNeedle.")
    return try {
        val deck = read("discover/queue")
        require(deck.opt("queue_id") is String)
        val seen = mutableSetOf<String>()
        val albums = deck.optJSONArray("items").objects().mapNotNull { row ->
            val id = row.mbid("musicbrainz_id") ?: return@mapNotNull null
            val owned = row.opt("in_library") as? Boolean ?: return@mapNotNull null
            val artist = row.label("artist_name")
            val name = row.label("title")
            if (artist.isEmpty() || name.isEmpty() || !seen.add(id)) return@mapNotNull null
            // The deck has no local IDs. Resolve an owned group only when opened.
            JSONObject().put("musicbrainz_id", id).put("title", name).put("artist_name", artist)
                .put("in_library", owned).put("artist_id", row.mbid("artist_id"))
                .exploreItem(ExploreSection.Popular, row.label("recommendation_reason"), RecommendationOrigin.Deck)
        }
        rows + DiscoverGuide(title, albums, block = DiscoverBlock.Deck, deckId = deck.getString("queue_id"))
    } catch (e: CancellationException) { throw e }
      catch (e: SessionExpired) { throw e }
      catch (_: Exception) { message("Couldn’t load Discover queue. Refresh to retry.") }
}

// Keep only the preceding page's identities with each cursor. Returning from
// an album or backing up a page restores the exact prefix to exclude.
class GuideCursor internal constructor(val value: String, internal val previous: Set<String>) {
    constructor(value: String) : this(value, emptySet())
}

class ReleaseList internal constructor(val items: List<ExploreItem>, val nextPage: GuideCursor?, val total: Int) {
    val cursor get() = nextPage?.value
}

suspend fun DroppedNeedle.Session.artistReleases(after: String? = null) =
    artistReleases(after?.let { require(it.isNotEmpty()); listOf(GuideCursor(it)) }.orEmpty())

suspend fun DroppedNeedle.Session.artistReleases(pages: List<GuideCursor>): ReleaseList {
    val after = pages.lastOrNull()?.value?.ifEmpty { null }
    val params = mutableMapOf("limit" to "50")
    if (after != null) params["cursor"] = after.also { require(it.length in 1..8192) }
    val page = read("discover/new-releases", params = params)
    val rows = page.getJSONArray("items")
    val total = page.get("total") as Int
    require(rows.length() <= 50 && total >= rows.length())
    val next = if (page.isNull("next_cursor")) null else (page.get("next_cursor") as String).also {
        require(it.length in 1..8192 && pages.none { page -> page.value == it } && rows.length() > 0)
    }
    val earlier = pages.flatMapTo(hashSetOf()) { it.previous }
    val current = mutableSetOf<String>()
    val items = rows.objects().mapNotNull { it.suggestedAlbum() }.filter { item ->
        val key = item.album?.group?.let { "group:$it" }
            ?: item.album?.albumID?.let { "album:$it" } ?: return@filter true
        key !in earlier && current.add(key)
    }
    return ReleaseList(items, next?.let { GuideCursor(it, current) }, total)
}

/** Only issue library reads after a selection. Bound work even for unusually large server lists. */
class GuideBatch private constructor(private val items: List<ExploreItem>, private val range: String) {
    val title get() = label(AppLanguage.en)
    fun label(language: AppLanguage) = language[InterfaceLabel.GuideFind] + range
    val count get() = items.size
    companion object {
        fun choices(rows: List<ExploreItem>): List<GuideBatch> {
            val songs = rows.filter { it.canPlay || it.canLookUp }
            if (songs.size < 2) return emptyList()
            return songs.chunked(25).mapIndexed { index, entries ->
                val start = 25 * index
                val range = when {
                    songs.size <= 25 -> ""
                    entries.size == 1 -> " · " + (start + 1)
                    else -> " · " + (start + 1) + "–" + (start + entries.size)
                }
                GuideBatch(entries, range)
            }
        }
    }

    // Read each title or album once, keeping the original order and repeated queue entries.
    suspend fun resolve(session: DroppedNeedle.Session): List<Track> {
        val matches = arrayOfNulls<Track>(items.size)
        for (indices in items.indices.groupBy { items[it].guideQuery }.values) {
            currentCoroutineContext().ensureActive()
            val candidates = session.guideCandidates(items[indices.first()])
            for (index in indices) matches[index] = items[index].match(candidates)
        }
        return matches.filterNotNull()
    }
}

internal data class GuideSong(val artist: String, val album: String, val recording: String?,
                              val group: String? = null, val artistID: String? = null)

private fun String.comparable() = Normalizer.normalize(trim(), Normalizer.Form.NFC).lowercase()
private val ExploreItem.guideQuery get() = local?.let { "album:" + it.id } ?: "title:$title"

internal fun ExploreItem.match(candidates: List<Track>): Track? {
    val target = song ?: return null
    if (target.recording != null) {
        val exact = candidates.filter { it.seed?.recording == target.recording }
        // Stay strict when DN already linked a specific album and recording.
        if (exact.isNotEmpty() || local != null) return exact.distinctBy { it.id }.singleOrNull()
    }
    if (target.artist.isBlank()) return null
    val name = title.comparable()
    val artist = target.artist.comparable()
    val album = target.album.comparable()
    return candidates.asSequence().filter { track ->
        val seed = track.seed
        (target.recording == null || seed?.recording == null) &&
            (target.group == null || seed?.album == null || target.group == seed.album) &&
            (target.artistID == null || seed?.artist == null || target.artistID == seed.artist) &&
            name == track.title.comparable() &&
            artist == track.artist.ifBlank { track.albumArtistName.orEmpty() }.comparable() &&
            (album.isEmpty() || album == track.album.comparable())
    }.distinctBy { it.id }.singleOrNull()
}

suspend fun DroppedNeedle.Session.guideTrack(item: ExploreItem): Track? {
    if (!item.canPlay && !item.canLookUp) return null
    return item.match(guideCandidates(item))
}

// Do not select the first copy before checking later pages for duplicates or a stronger ID.
private suspend fun DroppedNeedle.Session.guideCandidates(item: ExploreItem): List<Track> {
    val album = item.local
    val seen = hashSetOf<String>()
    val songs = mutableListOf<Track>()
    var after: String? = null
    repeat(if (album == null) 5 else 10) {
        currentCoroutineContext().ensureActive()
        val page = tracks(false, after, album, term = if (album == null) item.title else "", limit = 100)
        currentCoroutineContext().ensureActive()
        page.tracks.filterTo(songs) { album == null || it.albumId == album.id }
        val cursor = page.next ?: return songs
        if (!seen.add(cursor) || page.tracks.isEmpty()) return emptyList()
        after = cursor
    }
    return emptyList()
}

/** Only a visible, owned DN playlist can seed a request. No playlist entries are written. */
class PlaylistSeed internal constructor(val id: String, val title: String, val category: String)

suspend fun DroppedNeedle.Session.playlistSeeds(): List<PlaylistSeed> {
    val response = read("playlists")
    require(response.has("playlists") && response.optJSONArray("playlists") != null)
    return playlistPicks(response, ownedOnly = true).distinctBy { it.pin.id }
        .map { PlaylistSeed(it.pin.id, it.pin.title, it.shelf) }
}

suspend fun DroppedNeedle.Session.suggestionsFor(seed: PlaylistSeed): DiscoverGuide {
    val body = JSONObject().put("playlist_id", identifier(seed.id)).put("count", 15)
    val reply = mutate("POST", listOf("discover", "playlist-suggestions"), body)
    require(reply.status == 200)
    val response = reply.json()
    require(response.opt("playlist_id") == seed.id)
    val chart = response.getJSONObject("suggestions")
    require(chart.optJSONArray("items") != null)
    return DiscoverGuide(seed.title, chartItems(chart), notice = chart.label("fallback_message"), block = DiscoverBlock.Playlist)
}
