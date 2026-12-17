package app.otohari.core

enum class TrackLink(val label: String) {
    Artist("View artist"), Album("View album");

    fun target(track: Track): Pin? {
        if (this == Album) return track.albumPin?.takeIf { runCatching { identifier(it.id) }.isSuccess }
        val name = track.artist.trim()
        if (name.isEmpty()) return null
        // A guest track belongs to its credited artist. A compilation artist is not a substitute.
        val id = track.artistId ?: track.albumArtistId?.takeIf { track.albumArtistName?.trim() == name } ?: return null
        if (runCatching { identifier(id) }.isFailure) return null
        return Pin(Kind.Artist, id, name, seed = track.seed?.artist?.let { RadioSeed(it, null, null, null) })
    }
}

// Playlist and station entries may lack library IDs. Only accept the same local file.
suspend fun DroppedNeedle.Session.resolveLink(track: Track, link: TrackLink): Pin? {
    link.target(track)?.let { return it }
    val row = trackDetails(track) ?: return null
    if (track.albumId.isNotBlank() && row.optionalID("album_id") != track.albumId) return null
    return link.target(row.libraryTrack())
}
