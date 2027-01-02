package app.otohari.core

import org.json.JSONObject

/** The released genre route accepts one name, bounded by UTF-8 bytes. */
fun genreGuide(input: String): DiscoverGuide? {
    val name = genreName(input) ?: return null
    return DiscoverGuide(name, emptyList(), block = DiscoverBlock.Genres, genre = Pin(Kind.Genre, name, name))
}

private fun genreName(input: String): String? {
    val name = input.trim()
    if (name.toByteArray().size !in 1..200 || name.any { it.isISOControl() || it == '\\' } ||
        name.split('/').any { it == "." || it == ".." }) return null
    return name
}

/** Keep DN order on Discover. Only index the full list when the picker opens. */
class GenreDirectory(rows: List<Pick>) {
    companion object {
        private fun names(rows: List<Pick>) = rows.asSequence().filter { it.pin.kind == Kind.Genre }
            .mapNotNull { genreName(it.pin.id) }.distinctBy { it.lowercase() }

        fun preview(rows: List<Pick>) = names(rows).take(4).toList()
    }

    private val entries = names(rows).map { it to DownloadSearch.fold(it) }.sortedBy { it.second }.toList()

    data class Matches(val names: List<String>, val exact: String?)

    fun search(term: String): Matches {
        val text = term.trim()
        val query = DownloadSearch.fold(text)
        var exact: String? = null
        val first = mutableListOf<String>()
        val other = mutableListOf<String>()
        for ((name, key) in entries) {
            // Keyboard submission must use the original DN spelling, including accents.
            if (key == query && (exact == null || name.equals(text, ignoreCase = true))) exact = name
            when {
                key.startsWith(query) -> first.add(name)
                key.contains(query) -> other.add(name)
            }
        }
        first.addAll(other)
        return Matches(first, exact)
    }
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
