package app.otohari.core

import org.json.JSONObject

/** Ranked local matches. An external hit or MusicBrainz ID is never a file or collection key. */
internal suspend fun DroppedNeedle.Session.librarySearch(query: String, hints: Boolean = false): BrowsePage {
    if (query.isBlank() || SongLink.present(query)) return BrowsePage()
    val response = read("search", params = mapOf("q" to query, "scope" to "library",
        "buckets" to "artists,albums,tracks", "limit_artists" to if (hints) "5" else "24",
        "limit_albums" to if (hints) "5" else "40", "limit_tracks" to if (hints) "5" else "24"))
    return libraryMatches(response, libraryAccess)
}

internal fun libraryMatches(response: JSONObject, access: LibraryAccess? = null): BrowsePage {
    fun JSONObject.label(key: String) = if (isNull(key)) "" else optString(key).trim()
    fun matches(kind: String, limit: Int) = response.getJSONArray(kind + "s").objects().filter {
        it.opt("in_library") == true && it.label("kind") == kind && it.label("title").isNotEmpty() &&
            it.opt("id") is String && runCatching { identifier(it.getString("id")) }.isSuccess
    }.distinctBy { it.getString("id") }.take(limit)
    val artists = matches("artist", 24).map {
        Pick(Pin(Kind.Artist, it.getString("id"), it.label("title"), it.label("disambiguation"), seed = it.collectionSeed(Kind.Artist)), "Artists")
    }
    val albums = matches("album", 40).map {
        Pick(Pin(Kind.Album, it.optionalID("local_album_id") ?: it.getString("id"), it.label("title"), it.libraryDetail(it.label("artist")), seed = it.collectionSeed(Kind.Album)), "Albums")
    }
    val heldTracks = matches("track", 24)
    fun blocked(row: JSONObject) = row.place() == AlbumPlace.Waiting || access?.direct(row.place()) == false
    val songs = heldTracks.mapNotNull { row ->
        if (!row.isNull("remote_track") || blocked(row)) return@mapNotNull null
        val info = row.optJSONObject("track") ?: return@mapNotNull null
        val album = runCatching { identifier(info.opt("album_id") as String) }.getOrNull() ?: return@mapNotNull null
        Track(row.getString("id"), row.label("title"), row.label("artist"), info.label("album_title"),
            album, info.duration(), seed = info.seed(),
            trackNumber = info.positiveNumber("track_number"), discNumber = info.positiveNumber("disc_number"),
            artistId = info.optionalID("artist_id"), year = row.releaseYear(), format = info.sourceFormat(), sourceAudio = info.sourceAudio())
    }
    // Keep a restricted search hit discoverable through its album, outside the playable song list.
    val unavailable = heldTracks.mapNotNull { row ->
        if (!blocked(row)) return@mapNotNull null
        val id = row.optionalID("local_album_id") ?: return@mapNotNull null
        val title = row.optJSONObject("track")?.label("album_title")?.takeIf { it.isNotBlank() } ?: row.label("title")
        Pick(Pin(Kind.Album, id, title, row.libraryDetail(row.label("artist"))), "Albums")
    }
    return BrowsePage(TrackPage(songs, null), artists + (albums + unavailable).distinctBy { it.pin.id })
}
