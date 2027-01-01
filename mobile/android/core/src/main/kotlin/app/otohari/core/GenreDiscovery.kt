package app.otohari.core

import org.json.JSONObject

/** The released genre route accepts one name, bounded by UTF-8 bytes. */
fun genreGuide(input: String): DiscoverGuide? {
    val name = input.trim()
    if (name.toByteArray().size !in 1..200 || name.any { it.isISOControl() || it == '\\' } ||
        name.split('/').any { it == "." || it == ".." }) return null
    return DiscoverGuide(name, emptyList(), block = DiscoverBlock.Genres, genre = Pin(Kind.Genre, name, name))
}

// An unlisted style can have recommendations on DN. Keep it outside library results and selection.
fun BrowseSource.genreSearchGuide(picks: List<Pick>, libraryOnly: Boolean, offline: Boolean): DiscoverGuide? {
    if (destination != Destination.Genres || detail != null || section != null || libraryOnly || offline ||
        SongLink.present(query)) return null
    val target = genreGuide(query) ?: return null
    return target.takeUnless {
        picks.any { it.pin.kind == Kind.Genre && it.pin.id.trim().equals(target.title, ignoreCase = true) }
    }
}

suspend fun DroppedNeedle.Session.genrePage(genre: Pin, offset: Int = 0): ExplorePage {
    require(genre.kind == Kind.Genre && genreGuide(genre.id)?.title == genre.id && offset in 0..Int.MAX_VALUE - 24)
    val response = genreDocument(genre.id, offset)
    require(response.opt("genre") == genre.id)
    fun rows(section: JSONObject?): List<ExploreItem> {
        if (section == null) return emptyList()
        val albums = section.optJSONArray("albums").objects().mapNotNull {
            it.exploreItem(ExploreSection.Popular, (it.opt("release_date") as? String).orEmpty())
        }
        val artists = section.optJSONArray("artists").objects().mapNotNull { it.exploreItem(ExploreSection.Trending) }
        return albums + artists
    }
    // DN repeats the same library section on every popular page.
    val owned = if (offset == 0) rows(response.optJSONObject("library")) else emptyList()
    val popular = response.optJSONObject("popular")
    val more = popular?.opt("has_more_artists") == true || popular?.opt("has_more_albums") == true
    // Accept local album identifiers only. Never forward a URL from a genre response.
    val covers = response.optJSONObject("genre_artwork")?.optJSONArray("albums").objects().asSequence()
        .mapNotNull { it.opt("album_id") as? String }.map { "album:$it" }
        .filter { CollectionArt.path(it) != null }.distinct().take(4).toList()
    return ExplorePage(owned + rows(popular), if (more) offset + 24 else null, "",
        genreLibraryCount = owned.size, genreCovers = covers)
}
