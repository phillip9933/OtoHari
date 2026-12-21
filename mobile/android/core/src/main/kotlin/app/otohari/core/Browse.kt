package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

enum class Kind { Track, Album, Artist, Genre, Playlist, Smart, LocalSmart, Mix, CustomMix, Similar, Radio, CatalogAlbum, CatalogArtist }

private val Kind.catalogOnly get() = this == Kind.CatalogAlbum || this == Kind.CatalogArtist
val Pin.catalogOnly get() = kind.catalogOnly
val Pin.catalogTile: String? get() = when (kind) {
    Kind.CatalogAlbum -> "group:$id"
    Kind.CatalogArtist -> "artist:$id"
    else -> null
}

// Catalog identifiers are not library IDs. Reopen details with fresh ownership and request state.
val CatalogItem.homePin: Pin? get() {
    if (kind != CatalogKind.Album || title.isBlank()) return null
    val id = group?.lowercase()?.takeIf(mbid::matches) ?: return null
    return Pin(Kind.CatalogAlbum, id, title, artist)
}
val CatalogArtist.homePin: Pin get() = local ?: Pin(Kind.CatalogArtist, id, name, detail)
val Pin.catalogAlbum: CatalogItem? get() = if (kind == Kind.CatalogAlbum)
    CatalogItem(CatalogKind.Album, title, detail, "", false, group = id) else null
val Pin.catalogArtist: CatalogArtist? get() = if (kind == Kind.CatalogArtist)
    CatalogArtist(id, title, detail, null) else null

data class Pin(val kind: Kind, val id: String, val title: String, val detail: String = "",
               val album: String = "", val albumId: String = "", val durationSeconds: Double? = null,
               val loudness: Loudness = Loudness(), val seed: RadioSeed? = null,
               val trackNumber: Int? = null, val discNumber: Int? = null,
               val artistId: String? = null, val dateAdded: Double? = null,
               val albumArtistId: String? = null, val albumArtistName: String? = null,
               val year: Int? = null, val format: String? = null,
               internal val lastBatch: List<String> = emptyList(), internal val playlistArt: String? = null,
                 val sourceAudio: SourceAudio? = null) {
    init {
        if (kind.catalogOnly) require(id.matches(mbid) && title.isNotBlank())
    }

    internal fun withBatch(ids: Sequence<String>): Pin {
        if (kind != Kind.Radio && kind != Kind.Mix) return this
        val batch = ids.filter { id ->
            id.length <= 256 && id.none(Char::isISOControl) && runCatching { identifier(id) }.isSuccess
        }.take(100).toList()
        return if (batch.isEmpty() || batch == lastBatch) this else copy(lastBatch = batch)
    }
    fun remembering(tracks: List<Track>) = withBatch(tracks.asSequence().map { it.id })

    val label get() = label(AppLanguage.en)
    fun label(language: AppLanguage): String = language[when (kind) {
        Kind.Smart, Kind.LocalSmart -> InterfaceLabel.SmartList
        Kind.Mix -> InterfaceLabel.PinDaily
        Kind.CustomMix -> InterfaceLabel.PinCustom
        Kind.Radio -> InterfaceLabel.PinRadio
        Kind.Album, Kind.CatalogAlbum -> InterfaceLabel.MiniAlbum
        Kind.Artist, Kind.CatalogArtist -> InterfaceLabel.MiniArtist
        Kind.Playlist -> InterfaceLabel.PinPlaylist
        Kind.Genre -> InterfaceLabel.PinGenre
        Kind.Track -> InterfaceLabel.PinTrack
        Kind.Similar -> InterfaceLabel.PinSimilar
    }]

    // Translate only known generated details. Saved titles and credits are listener data.
    fun caption(language: AppLanguage, includeKind: Boolean = false): String = when {
        kind == Kind.CustomMix && detail == "Mix · On this device" -> language[InterfaceLabel.PinDeviceMix]
        kind == Kind.Radio && detail == "Library radio" -> language[InterfaceLabel.PinLibraryRadio]
        kind == Kind.Radio && detail == "Radio by sound" -> language[InterfaceLabel.PinSoundRadio]
        kind == Kind.LocalSmart && detail == "On this device" ->
            language[if (includeKind) InterfaceLabel.PinDeviceList else InterfaceLabel.PinDeviceOnly]
        detail.isBlank() -> label(language)
        includeKind -> label(language) + " · " + detail
        else -> detail
    }
    val key get() = "${kind.name}:$id"
    fun track() = Track(id, title, detail, album, albumId, durationSeconds, loudness, seed, trackNumber, discNumber, artistId, dateAdded, albumArtistId, albumArtistName, year, format, playlistArt, sourceAudio)
}

/** A preview can be a prefix of the loaded shelf. Count playable slots, not IDs or tiles. */
fun shelfSong(rows: List<Pick>, position: Int, loaded: List<Pick>, next: Continuation?): QuickSelection? {
    val pick = rows.getOrNull(position) ?: return null
    val song = pick.pin.directTrack ?: return null
    val index = (0 until position).count { rows[it].shelf == pick.shelf && rows[it].pin.kind == Kind.Track }
    val songs = loaded.mapNotNull { if (it.shelf == pick.shelf) it.pin.directTrack else null }
    if (songs.getOrNull(index)?.id != song.id) return null
    return QuickSelection(songs, index, next, null, false)
}

/** Map repeated songs by occurrence. A different queue with no clear match gets no marker. */
fun List<Track>.playingRow(queue: List<Track>, index: Int): Int? {
    val id = queue.getOrNull(index)?.id ?: return null
    if (this === queue) return index
    val first = indexOfFirst { it.id == id }
    if (first < 0) return null
    if (indexOfLast { it.id == id } == first) return first
    val ordinal = (0 until index).count { queue[it].id == id }
    if (count { it.id == id } != queue.count { it.id == id }) return null
    var preceding = 0
    return indices.firstOrNull { this[it].id == id && preceding++ == ordinal }
}

fun Track.pin() = Pin(Kind.Track, id, title, artist, album, albumId, durationSeconds, loudness, seed, trackNumber, discNumber, artistId, dateAdded, albumArtistId, albumArtistName, year, format, playlistArt = playlistArt, sourceAudio = sourceAudio)
data class Pick(val pin: Pin, val shelf: String, val tracks: List<Track> = emptyList(),
                val art: CollectionArt = CollectionArt.from(tracks), val mix: DailyMix? = null, internal val anniversary: Boolean = false,
                val serverPlays: Long? = null, val playlistTrackCount: Int? = null,
                val genreTrackCount: Int? = null) {
    // The listener chose this exact set of tracks. DN can refill a slot between
    // displaying the shelf and opening it. Saved pins have no live mix attached.
    val dailyMixPage: TrackPage? get() = if (pin.kind == Kind.Mix && mix != null)
        TrackPage(mix.tracks, null, dailyMix = pin, mix = mix) else null

    // Counts are private to the current page. Never embed them in a saved pin or its artwork cache.
    val subtitle: String get() {
        val text = pin.detail.ifBlank { pin.label }
        val total = serverPlays ?: return text
        return (if (total == 1L) "1 server play" else "$total server plays") + " · " + text
    }
}

// Persist only display metadata and scoped identifiers. Mix membership changes daily.
object Pins {
    fun encode(items: List<Pin>) = JSONArray().apply {
        items.distinctBy { it.key }.forEach {
            val row = JSONObject().put("kind", it.kind.name).put("id", it.id).put("title", it.title)
                .put("detail", it.detail)
            if (it.catalogOnly) {
                put(row)
                return@forEach
            }
            row.put("album", it.album).put("albumId", it.albumId)
                .put("duration_seconds", it.durationSeconds).put("gain", it.loudness.json()).put("radio", it.seed?.json())
                .put("track_number", it.trackNumber).put("disc_number", it.discNumber)
                .put("artist_id", it.artistId).put("date_added", it.dateAdded)
                .put("album_artist_id", it.albumArtistId).put("album_artist_name", it.albumArtistName)
                .put("year", it.year).put("format", it.format).put("playlistArt", it.playlistArt)
            it.sourceAudio?.write(row)
            if (it.lastBatch.isNotEmpty()) row.put("lastBatch", JSONArray(it.lastBatch))
            put(row)
        }
    }.toString()

    // An unreadable or newer pin list must not become an empty, editable list.
    fun decode(value: String): List<Pin> {
        val rows = JSONArray(value)
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val kind = Kind.valueOf(row.getString("kind"))
            if (kind.catalogOnly) return@List Pin(kind, row.getString("id").lowercase(), row.getString("title"), row.optString("detail"))
            Pin(kind, row.getString("id"), row.getString("title"),
                row.optString("detail"), row.optString("album"), row.optString("albumId"),
                row.duration(), row.optJSONObject("gain").loudness(), row.optJSONObject("radio").seed(),
                row.optInt("track_number").takeIf { it > 0 }, row.optInt("disc_number").takeIf { it > 0 },
                row.optionalID("artist_id"), row.dateAdded(), row.optionalID("album_artist_id"), row.albumArtistName(),
                row.releaseYear(), row.sourceFormat(), playlistArt = row.playlistArtKey(), sourceAudio = row.sourceAudio()).let { pin ->
                val ids = row.optJSONArray("lastBatch") ?: return@let pin
                pin.withBatch((0 until minOf(100, ids.length())).asSequence().mapNotNull { ids.opt(it) as? String })
            }
        }.distinctBy { it.key }
    }
}

internal fun JSONArray?.objects() = if (this == null) emptyList() else
    (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)
// Original library tags, independent of the selected streaming profile.
internal fun JSONObject.releaseYear(): Int? = (opt("year") as? Number)?.toDouble()
    ?.takeIf { it in 1.0..9999.0 && it % 1.0 == 0.0 }?.toInt()
private val formatLabel = Regex("[A-Za-z0-9][A-Za-z0-9_.+-]{0,31}")
internal fun JSONObject.sourceFormat(field: String = "format") = (opt(field) as? String)?.trim()
    ?.takeIf(formatLabel::matches)?.lowercase()
internal fun JSONObject.dateAdded() = (opt("date_added") as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0 }
internal fun JSONObject.albumArtistName() = (opt("album_artist_name") as? String)?.trim()?.takeIf { it.isNotEmpty() }
internal fun JSONObject.optionalID(key: String) = (opt(key) as? String)?.takeIf { runCatching { identifier(it) }.isSuccess }
// Daily mixes and library radio use file_format in DN v3. Library rows use format.
private fun JSONObject.discoverFormat() = sourceFormat("file_format") ?: sourceFormat()
private fun JSONObject.local(key: String) = text(key).takeIf { runCatching { identifier(it) }.isSuccess }

internal fun playlistRows(json: JSONObject) = playlistPicks(json).map { it.pin }

internal fun JSONObject.positiveNumber(key: String) = (opt(key) as? Int)?.takeIf { it > 0 }

/** Playlist positions include unavailable entries. Queue positions never do. */
sealed interface PlaylistSlot {
    data class Playable(val queueIndex: Int) : PlaylistSlot

    class Missing internal constructor(val mayReview: Boolean, val title: String, val artist: String, val album: String,
                                       val waiting: Boolean) : PlaylistSlot {
        val sample = if (!waiting && title.isNotBlank() && artist.isNotBlank())
            CatalogItem(CatalogKind.Track, title, artist, album, false) else null
    }
}

internal fun playlistTracks(json: JSONObject) = json.optJSONArray("tracks").objects().mapNotNull(::playlistSong)

internal fun playlistPage(json: JSONObject): TrackPage {
    val songs = mutableListOf<Track>()
    val editable = json.opt("is_redacted") == false && (json.opt("is_owner") == true || json.opt("can_edit") == true)
    var order: MutableList<PlaylistSlot>? = null
    for (row in json.optJSONArray("tracks").objects()) {
        val track = playlistSong(row)
        if (track != null) {
            order?.add(PlaylistSlot.Playable(songs.size))
            songs.add(track)
        } else {
            if (order == null) order = MutableList<PlaylistSlot>(songs.size) { PlaylistSlot.Playable(it) }
            fun name(key: String) = (row.opt(key) as? String)?.trim().orEmpty()
            val waiting = row.place() == AlbumPlace.Waiting
            val review = !waiting && editable && row.opt("source_type") == "" && row.local("id") != null
            order.add(PlaylistSlot.Missing(review, name("track_name"), name("artist_name"), name("album_name"), waiting))
        }
    }
    return TrackPage(songs, null, playlistOrder = order)
}

internal fun JSONObject.playlistArtKey() =
    (opt("playlistArt") as? String)?.takeIf { CollectionArt.songPath(it) != null }

private fun playlistSong(it: JSONObject): Track? {
    // A local file can still require approval. Shared on_server entries are playable.
    if (it.place() == AlbumPlace.Waiting) return null
    val sources = it.optJSONArray("available_sources")
    val id = when {
        it.text("source_type") == "local" -> it.local("library_file_id") ?: it.local("track_source_id")
        sources != null && (0 until sources.length()).any { i -> sources.optString(i) == "local" } -> it.local("library_file_id")
        else -> null
    } ?: return null
    return Track(id, it.text("track_name"), it.text("artist_name"), it.text("album_name"), it.local("local_album_id") ?: it.local("album_id").orEmpty(), it.duration(), it.loudness(true), it.seed(),
        it.positiveNumber("track_number"), it.positiveNumber("disc_number"), year = it.releaseYear(), format = it.sourceFormat(),
        playlistArt = CollectionArt.songKey(it.text("cover_url")), sourceAudio = it.sourceAudio())
}

internal fun JSONObject.collectionSeed(kind: Kind): RadioSeed? {
    val id = mbid("musicbrainz_id") ?: return null
    return when (kind) {
        Kind.Artist -> RadioSeed(id, null, null, null)
        Kind.Album -> RadioSeed(null, id, null, null)
        else -> null
    }
}

internal fun JSONObject.stationPin(): Pin? {
    val type = opt("radio_seed_type") as? String ?: return null
    val seed = opt("radio_seed_id") as? String ?: return null
    if (!validSeed(type, seed)) return null
    val name = text("title").replaceFirst(Regex("^Radio: *", RegexOption.IGNORE_CASE), "").ifBlank { seed }
    return Pin(Kind.Radio, "$type:$seed", name, "Library radio")
}

internal fun discoverRows(json: JSONObject, separateStations: Boolean = false, owner: Any? = null): List<Pick> = buildList {
    var anniversary = false
    fun album(row: JSONObject?, shelf: String) {
        val id = row?.local("local_id") ?: return
        if (row.optBoolean("in_library", true))
            add(Pick(Pin(Kind.Album, id, row.text("title"), row.text("artist_name"), seed = row.collectionSeed(Kind.Album)), shelf, anniversary = anniversary))
    }
    fun chart(row: JSONObject?) {
        if (row == null) return
        val shelf = row.text("title")
        row.stationPin()?.let {
            val parts = row.optJSONArray("items").objects().asSequence().filter { item -> item.text("kind") == "album" }
                .mapNotNull { item ->
                    item.mbid("musicbrainz_id")?.let { id -> "group:$id" }
                        ?: item.local("local_id")?.takeIf { item.opt("in_library") == true }?.let { id -> "album:$id" }
                }.filter { key -> CollectionArt.path(key) != null }.distinct().take(4).toList()
            add(Pick(it, "Radio stations", art = CollectionArt(parts)))
            if (separateStations) return
        }
        for (item in row.optJSONArray("items").objects()) when (item.text("kind")) {
            "album" -> album(item, shelf)
            "track" -> if (row.text("source") == "local" && row.text("type") == "tracks") {
                // TrackRef has no playable local file ID. Open only a known local album.
                item.local("local_album_id")?.let { id ->
                    add(Pick(Pin(Kind.Album, id, item.text("album_name"), item.text("artist_name")), shelf))
                }
            }
            "artist" -> if (item.opt("in_library") != false) item.local("local_id")?.let { add(Pick(Pin(Kind.Artist, it, item.text("name"), seed = item.collectionSeed(Kind.Artist)), shelf)) }
            "genre" -> add(Pick(Pin(Kind.Genre, item.text("name"), item.text("name")), shelf))
        }
    }
    for (section in json.optJSONArray("sections").objects()) {
        anniversary = section.text("key") == HomeShelf.Anniversaries.key
        val c = section.optJSONObject("content") ?: continue
        when (c.text("shape")) {
            "mixes" -> for (mix in c.optJSONArray("mixes").objects()) {
                val contents = DailyMix(mix, owner)
                if (contents.entries.isNotEmpty()) add(Pick(Pin(Kind.Mix, mix.text("id"), mix.text("name")),
                    "Daily mixes", contents.tracks, contents.art, contents))
            }
            "shelf" -> chart(c.optJSONObject("shelf"))
            "shelves" -> c.optJSONArray("shelves").objects().forEach { chart(it) }
            "because" -> c.optJSONArray("entries").objects().forEach { chart(it.optJSONObject("section")) }
            "own_shelves" -> {
                val shelves = c.optJSONObject("own_shelves") ?: continue
                for ((key, name) in listOf("played_a_lot" to "Rediscover", "never_played" to "Never played"))
                    shelves.optJSONArray(key).objects().forEach { album(it.optJSONObject("album"), name) }
            }
            "new_releases" -> c.optJSONObject("new_releases")?.optJSONArray("releases").objects()
                .forEach { album(it.optJSONObject("album"), "New releases") }
            "picks" -> c.optJSONObject("picks")?.optJSONArray("items").objects()
                .forEach { album(it.optJSONObject("album"), "Top picks") }
        }
    }
}.filter { it.pin.id.isNotBlank() && it.pin.title.isNotBlank() }.distinctBy { it.anniversary to it.pin.key }

private fun validSeed(type: String, seed: String) =
    type in listOf("artist", "album", "genre", "track", "playlist") &&
        seed.isNotBlank() && seed.length <= 512 && seed.none { it.isISOControl() }

// Album and artist seeds must be MusicBrainz IDs. Local collection IDs only identify the detail view.
val Pin.libraryRadio: Pin? get() {
    val type = kind.name.lowercase()
    val value = when (kind) {
        Kind.Album -> seed?.album
        Kind.Artist -> seed?.artist
        Kind.Track, Kind.Genre, Kind.Playlist -> id
        else -> null
    } ?: return null
    return if (validSeed(type, value)) Pin(Kind.Radio, "$type:$value", title, "Library radio") else null
}

val Track.soundRadio: Pin? get() = if (validSeed("track", id))
    Pin(Kind.Radio, "sound:$id", title, "Radio by sound") else null

internal fun Pin.radioRequest(excludeTrackIds: List<String> = emptyList()): JSONObject {
    val sound = id.startsWith("sound:")
    val type = if (sound) "track" else id.substringBefore(':')
    val seed = id.substringAfter(':', "")
    require(kind == Kind.Radio && validSeed(type, seed))
    return JSONObject().put("seed_type", type).put("seed_id", seed).put("mode", "library").put("count", 25)
        .apply {
            if (sound) put("sound_only", true)
            val excluded = excludeTrackIds.asSequence().filter { it.isNotBlank() }.distinct().take(100).toList()
            if (excluded.isNotEmpty()) {
                val history = JSONArray()
                for (trackId in excluded) history.put(JSONObject().put("local_track_id", trackId))
                put("station_tracks", history)
            }
        }
}

internal fun radioTracks(result: JSONObject) = result.getJSONArray("tracks").objects().mapNotNull { row ->
    if (row.opt("in_library") != true) return@mapNotNull null
    val id = row.local("local_file_id") ?: return@mapNotNull null
    val album = row.local("local_album_id")
    Track(id, row.text("track_name"), row.text("artist_name"), row.text("album_name"),
        album.orEmpty(), row.duration(), row.loudness(true), row.seed(),
        year = row.releaseYear(), format = row.discoverFormat(),
        playlistArt = if (album == null) row.mbid("release_group_mbid")?.let { "group:$it" } else null,
        sourceAudio = row.sourceAudio())
}.distinctBy { it.id }.take(25)

val Track.similarPin get() = Pin(Kind.Similar, id, "More like $title", artist)
