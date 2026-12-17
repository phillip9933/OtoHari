package app.otohari.core

import org.json.JSONObject

enum class ExploreSection(val title: String, internal val route: String, val chart: Boolean = false) {
    Popular("Popular", "home/popular/albums", true),
    Trending("Trending artists", "home/trending/artists", true),
    Top("Your top albums", "home/your-top/albums", true),
    Following("Following", "following/artists"),
    Releases("New releases", "following/new-releases/recent"),
    Concerts("Concerts", "following/concerts")
}

enum class ChartPeriod(val title: String, internal val value: String) {
    Week("This week", "this_week"), Month("This month", "this_month"),
    Year("This year", "this_year"), All("All time", "all_time")
}

class ExploreItem internal constructor(val title: String, val subtitle: String, val artist: CatalogArtist? = null,
                                       val album: ArtistEntry? = null, val local: Pin? = null,
                                       val trackPreview: CatalogItem? = null, val note: String = "",
                                       internal val song: GuideSong? = null,
                                       val recommendation: Recommendation? = null, val fromJamBase: Boolean = false,
                                       internal val hasLibraryAlbum: Boolean = false, internal val matchPercent: Int? = null) {
    internal val needsCatalog get() = trackPreview != null || (artist != null && local == null) ||
        (album?.group != null && album.albumID == null)
    val canLookUp get() = song != null && local == null
    val canPlay get() = song != null && local?.kind == Kind.Album
    internal var songArt: String? = null
    val tile get() = songArt ?: local?.takeIf { it.kind == Kind.Album }?.let { "album:" + it.id }
        ?: artist?.let { "artist:" + it.id } ?: album?.group?.let { "group:$it" }
        ?: album?.albumID?.let { "album:$it" } ?: song?.group?.let { "group:$it" }
}
class ExplorePage(val items: List<ExploreItem>, val next: Int?, val notice: String,
                  val seenSection: ExploreSection? = null, internal val genreLibraryCount: Int? = null) {
    val hasJamBase = items.any { it.fromJamBase }
    fun heading(index: Int): String? {
        val owned = genreLibraryCount ?: return null
        return when {
            index !in items.indices -> null
            index == owned -> "Popular"
            index == 0 -> "In your library"
            else -> null
        }
    }
}

private fun JSONObject.field(key: String) = (opt(key) as? String)?.trim().orEmpty()
private fun JSONObject.ownedID() = if (opt("in_library") == true)
    (opt("local_id") as? String)?.let { runCatching { identifier(it) }.getOrNull() } else null
private fun info(vararg values: String) = values.filter(String::isNotEmpty).joinToString(" · ")

internal fun JSONObject.exploreItem(section: ExploreSection, note: String = "",
                                    origin: RecommendationOrigin? = null, matchPercent: Int? = null): ExploreItem? {
    val concerts = section == ExploreSection.Concerts
    val id = mbid(if (section.chart) "musicbrainz_id" else "artist_mbid")
    val local = ownedID()
    val plays = optInt("listen_count").takeIf { it > 0 }?.let { if (it == 1) "1 play" else "$it plays" }.orEmpty()
    if (concerts || section == ExploreSection.Trending || section == ExploreSection.Following) {
        val name = field(if (concerts) "artist_name" else "name").ifEmpty { return null }
        val pin = local?.let { Pin(Kind.Artist, it, name, seed = id?.let { value -> RadioSeed(value, null, null, null) }) }
        val artist = id?.let { CatalogArtist(it, name, "", pin) }
        val detail = if (concerts) {
            // Credit the server-selected source even on a truncated Home or TV card.
            val source = when (field("source")) {
                "jambase" -> "JamBase"
                "ticketmaster" -> "Ticketmaster"
                "skiddle" -> "Skiddle"
                else -> ""
            }
            val status = when (field("status")) {
                "cancelled" -> "Cancelled"
                "rescheduled" -> "Rescheduled"
                else -> ""
            }
            val matched = field("matched_city")
            val distance = (opt("distance_km") as? Number)?.toDouble()?.takeIf { it in 0.0..500.0 && matched.isNotEmpty() }
                ?.let { (if (it < 1) "<1" else it.toString()) + " km" +
                    (if (field("city").equals(matched, ignoreCase = true)) "" else " from $matched") }.orEmpty()
            info(source, status, name, field("local_date"), field("venue_name"),
                field("city").ifBlank { if (distance.isEmpty()) matched else "" }, field("region"), field("country_code"), distance)
        } else info(plays, if (pin != null) "In library" else "")
        return ExploreItem(if (concerts) field("event_name").ifEmpty { name } else name, detail,
            artist = artist, local = pin, fromJamBase = concerts && field("source") == "jambase")
    }
    val group = if (section.chart) id else mbid("release_group_mbid")
    val title = field("title").ifBlank { return null }
    val artist = field("artist_name")
    val owned = opt("in_library") == true && (group != null || local != null)
    val date = if (section.chart) optInt("year").takeIf { it in 1..9999 }?.toString().orEmpty() else field("first_release_date")
    val item = CatalogItem(CatalogKind.Album, title, artist, date, opt("requested") == true, group,
        opt("in_library") == false && (section == ExploreSection.Releases || opt("requested") == false))
    val detail = info(artist, date, plays, if (owned) "In library" else if (item.requested) "Requested" else "")
    val recommendation = if (origin != null && group != null && artist.isNotEmpty())
        Recommendation(origin, group, mbid("artist_id"), title, artist) else null
    return ExploreItem(title, detail, album = ArtistEntry(item, group, owned, local), note = note, recommendation = recommendation,
        hasLibraryAlbum = opt("in_library") == true || field("local_id").isNotBlank(), matchPercent = matchPercent)
}

suspend fun DroppedNeedle.Session.explore(section: ExploreSection, period: ChartPeriod = ChartPeriod.Month, offset: Int = 0): ExplorePage {
    require(offset >= 0 && (section.chart || offset == 0))
    val params = when {
        section.chart -> mapOf("range" to period.value, "limit" to "24", "offset" to offset.toString())
        section == ExploreSection.Releases -> mapOf("days" to "90", "include_owned" to "true", "limit" to "100")
        else -> emptyMap()
    }
    val response = read(section.route, params = params)
    val rows = response.getJSONArray(if (section == ExploreSection.Following) "artists" else "items")
    val notice = when {
        section == ExploreSection.Concerts && response.opt("configured") == false -> "Concert listings aren’t configured on this server."
        section == ExploreSection.Releases -> "Artists you follow · Last 90 days · Up to 100 releases"
        else -> ""
    }
    val next = if (section.chart && response.opt("has_more") == true) {
        val limit = response.getInt("limit")
        require(response.getInt("offset") == offset && limit in 1..(Int.MAX_VALUE - offset))
        offset + limit
    } else null
    val items = rows.objects().mapNotNull { it.exploreItem(section) }
    val seen = section.takeIf { items.size == rows.length() && (it == ExploreSection.Releases ||
        (it == ExploreSection.Concerts && response.opt("configured") != false)) }
    return ExplorePage(items, next, notice, seen)
}
