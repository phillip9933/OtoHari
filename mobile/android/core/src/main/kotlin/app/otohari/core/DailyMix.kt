package app.otohari.core

import org.json.JSONObject

/** A recommendation has a place in the mix but never a position in the playback queue. */
class DailyMix internal constructor(mix: JSONObject, owner: Any?) {
    class Entry internal constructor(
        val title: String, val artist: String, val album: String, val queueIndex: Int?,
        val localAlbum: Pin?, val details: CatalogItem?, val tile: String?, val request: CatalogRecording?,
        val sample: CatalogItem?, val reason: String?
    ) {
        val subtitle get() = subtitle(AppLanguage.en)
        fun subtitle(language: AppLanguage) = listOfNotNull(if (queueIndex == null) language[InterfaceLabel.MixNew] else null, artist, album)
            .filter(String::isNotBlank).joinToString(" · ")
    }

    val entries: List<Entry>
    val tracks: List<Track>
    val summary get() = summary(AppLanguage.en)
    fun summary(language: AppLanguage) = language[InterfaceLabel.MixCounts]
        .replace("{owned}", tracks.size.toString()).replace("{new}", (entries.size - tracks.size).toString())
    val art: CollectionArt

    init {
        val songs = mutableListOf<Track>()
        val rows = mix.optJSONArray("tracks").objects()
        // A mix can contain repeated recordings. A local copy anywhere rules out a request.
        val owned = rows.mapNotNull { if (it.isNull("local_track_id")) null else it.mbid("recording_mbid") }.toSet()
        entries = rows.mapNotNull { row ->
            val songID = row.optionalID("local_track_id")
            val title = row.name("title")
            if (title.isEmpty() && songID == null) return@mapNotNull null
            val artist = row.name("artist_name")
            val album = row.optJSONObject("album") ?: JSONObject()
            val record = album.name("title")
            val credit = album.name("artist_name").ifEmpty { artist }
            val group = album.mbid("musicbrainz_id")
            val held = album.optionalID("local_id")?.takeUnless { album.opt("in_library") == false }
            val index = songID?.let {
                val position = songs.size
                songs.add(Track(it, title, artist, record, held.orEmpty(), row.duration(), row.loudness(true),
                    row.seed(album), year = row.releaseYear() ?: album.releaseYear(),
                    format = row.sourceFormat("file_format") ?: row.sourceFormat(),
                    playlistArt = if (held == null) group?.let { "group:$it" } else null, sourceAudio = row.sourceAudio()))
                position
            }
            val local = if (held != null && record.isNotEmpty())
                Pin(Kind.Album, held, record, credit, seed = album.collectionSeed(Kind.Album)) else null
            val details = if (group != null && record.isNotEmpty() && local == null)
                CatalogItem(CatalogKind.Album, record, credit, "", album.opt("requested") == true, group) else null
            val tile = (held?.let { "album:$it" } ?: group?.let { "group:$it" })?.takeIf { CollectionArt.path(it) != null }
            val recording = row.mbid("recording_mbid")
            val request = if (owner != null && row.opt("kind") == "new" && row.isNull("local_track_id") &&
                recording != null && recording !in owned && artist.isNotEmpty() && title.isNotEmpty() &&
                album.opt("requested") != true) {
                CatalogRecording(owner, recording, title, artist, record, group, null, row.mbid("artist_mbid"),
                    null, true)
            } else null
            // A mix slot can rotate while open. Bind to this recording and the session that read it.
            val sample = when {
                index != null -> owner?.let { libraryTrackSample(songs[index], it) }
                artist.isNotBlank() && title.isNotBlank() -> CatalogItem(CatalogKind.Track, title, artist, record, false)
                else -> null
            }
            val reason = if (index == null) row.optJSONObject("reason")?.name("line")?.takeIf { it.isNotEmpty() } else null
            Entry(title, artist, record, index, local, details, tile, request, sample, reason)
        }
        tracks = songs
        art = CollectionArt(entries.mapNotNull { it.tile }.distinct().take(4))
    }
}

private fun JSONObject.name(key: String) = (opt(key) as? String)?.trim().orEmpty()
