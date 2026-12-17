package app.otohari.core

import org.json.JSONObject

/** Ranked local matches. An external hit or MusicBrainz ID is never a file or collection key. */
internal suspend fun DroppedNeedle.Session.librarySearch(query: String, hints: Boolean = false): BrowsePage {
    if (query.isBlank() || SongLink.present(query)) return BrowsePage()
    val response = read("search", params = mapOf("q" to query, "scope" to "library",
        "buckets" to "artists,albums,tracks", "limit_artists" to if (hints) "5" else "24",
        "limit_albums" to if (hints) "5" else "40", "limit_tracks" to if (hints) "5" else "24"))
    return libraryMatches(response)
}

internal fun libraryMatches(response: JSONObject): BrowsePage {
    fun JSONObject.label(key: String) = if (isNull(key)) "" else optString(key).trim()
    fun matches(kind: String, limit: Int) = response.getJSONArray(kind + "s").objects().filter {
        it.opt("in_library") == true && it.label("kind") == kind && it.label("title").isNotEmpty() &&
            it.opt("id") is String && runCatching { identifier(it.getString("id")) }.isSuccess
    }.distinctBy { it.getString("id") }.take(limit)
    val artists = matches("artist", 24).map {
        Pick(Pin(Kind.Artist, it.getString("id"), it.label("title"), it.label("disambiguation"), seed = it.collectionSeed(Kind.Artist)), "Artists")
    }
    val albums = matches("album", 40).map {
        Pick(Pin(Kind.Album, it.getString("id"), it.label("title"), it.label("artist"), seed = it.collectionSeed(Kind.Album)), "Albums")
    }
    val songs = matches("track", 24).mapNotNull { row ->
        if (!row.isNull("remote_track")) return@mapNotNull null
        val info = row.optJSONObject("track") ?: return@mapNotNull null
        val album = runCatching { identifier(info.opt("album_id") as String) }.getOrNull() ?: return@mapNotNull null
        Track(row.getString("id"), row.label("title"), row.label("artist"), info.label("album_title"),
            album, info.duration(), seed = info.seed(),
            trackNumber = info.positiveNumber("track_number"), discNumber = info.positiveNumber("disc_number"),
            artistId = info.optionalID("artist_id"), year = row.releaseYear(), format = info.sourceFormat())
    }
    return BrowsePage(TrackPage(songs, null), artists + albums)
}
