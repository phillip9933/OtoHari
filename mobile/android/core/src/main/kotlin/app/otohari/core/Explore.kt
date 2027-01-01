package app.otohari.core

import org.json.JSONObject

enum class ExploreSection(val title: String, internal val route: String, val chart: Boolean = false) {
    Popular("Popular", "home/popular/albums", true),
    Trending("Trending artists", "home/trending/artists", true),
    Top("Your top albums", "home/your-top/albums", true),
    Following("Following", "following/artists"),
    Releases("New releases", "following/new-releases/recent"),
    Concerts("Concerts", "following/concerts");

    fun label(language: AppLanguage): String = language[when (this) {
        Popular -> InterfaceLabel.ExplorePopular
        Trending -> InterfaceLabel.ExploreTrending
        Top -> InterfaceLabel.ExploreTop
        Following -> InterfaceLabel.ExploreFollowing
        Releases -> InterfaceLabel.ExploreReleases
        Concerts -> InterfaceLabel.ExploreConcerts
    }]
}

enum class ChartPeriod(val title: String, internal val value: String) {
    Week("This week", "this_week"), Month("This month", "this_month"),
    Year("This year", "this_year"), All("All time", "all_time");

    fun label(language: AppLanguage): String = language[when (this) {
        Week -> InterfaceLabel.ThisWeek
        Month -> InterfaceLabel.ExploreMonth
        Year -> InterfaceLabel.ExploreYear
        All -> InterfaceLabel.ExploreAll
    }]
}

class ExploreItem internal constructor(val title: String, private val detail: String, val artist: CatalogArtist? = null,
                                       val album: ArtistEntry? = null, val local: Pin? = null,
                                       val trackPreview: CatalogItem? = null, val note: String = "",
                                       internal val song: GuideSong? = null,
                                       val recommendation: Recommendation? = null, val fromJamBase: Boolean = false,
                                       internal val hasLibraryAlbum: Boolean = false, internal val matchPercent: Int? = null,
                                       private val listens: Int? = null) {
    // Keep server credits and dates separate from generated status text.
    val subtitle get() = caption(AppLanguage.en)

    fun caption(language: AppLanguage): String {
        if (local?.kind == Kind.Genre) return language[InterfaceLabel.PinGenre]
        val count = listens ?: return detail
        val plays = when {
            count <= 0 -> ""
            count == 1 -> language[InterfaceLabel.SingleListen]
            else -> language[InterfaceLabel.ListenCount].replace("{count}", count.toString())
        }
        val status = when {
            album?.owned == true || local?.kind == Kind.Artist -> album?.place?.label ?: language[InterfaceLabel.ExploreOwnedBadge]
            album?.sample?.requested == true -> language[InterfaceLabel.PickRequested]
            else -> ""
        }
        return info(detail, plays, status)
    }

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
                  val seenSection: ExploreSection? = null, internal val genreLibraryCount: Int? = null,
                  private val stationHeadings: Map<Int, InterfaceLabel> = emptyMap(),
                  val genreCovers: List<String> = emptyList()) {
    val hasJamBase = items.any { it.fromJamBase }
    fun heading(index: Int, language: AppLanguage = AppLanguage.en): String? {
        val owned = genreLibraryCount ?: return stationHeadings[index]?.let { language[it] }
        return when {
            index !in items.indices -> null
            index == owned -> language[InterfaceLabel.ExplorePopular]
            index == 0 -> language[InterfaceLabel.ExploreLibrary]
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
    val local = optionalID("local_album_id") ?: ownedID()
    val listens = optInt("listen_count")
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
        } else ""
        return ExploreItem(if (concerts) field("event_name").ifEmpty { name } else name, detail,
            artist = artist, local = pin, listens = if (concerts) null else listens, fromJamBase = concerts && field("source") == "jambase")
    }
    val group = if (section.chart) id else mbid("release_group_mbid")
    val title = field("title").ifBlank { return null }
    val artist = field("artist_name")
    val owned = opt("in_library") == true && (group != null || local != null)
    val date = if (section.chart) optInt("year").takeIf { it in 1..9999 }?.toString().orEmpty() else field("first_release_date")
    val item = CatalogItem(CatalogKind.Album, title, artist, date, opt("requested") == true, group,
        opt("in_library") == false && (section == ExploreSection.Releases || opt("requested") == false),
        releaseDate = catalogDate())
    val detail = info(artist, date)
    val recommendation = if (origin != null && group != null && artist.isNotEmpty())
        Recommendation(origin, group, mbid("artist_id"), title, artist) else null
    return ExploreItem(title, detail, album = ArtistEntry(item, group, owned, local, place = place()), note = note, recommendation = recommendation,
        hasLibraryAlbum = opt("in_library") == true || field("local_id").isNotBlank(), matchPercent = matchPercent, listens = listens)
}

suspend fun DroppedNeedle.Session.explore(section: ExploreSection, period: ChartPeriod = ChartPeriod.Month,
                                         offset: Int = 0, upcoming: Boolean = false): ExplorePage {
    require(offset >= 0 && (section.chart || offset == 0))
    if (upcoming) require(section == ExploreSection.Releases && supportsDN36())
    val params = when {
        section.chart -> mapOf("range" to period.value, "limit" to "24", "offset" to offset.toString())
        upcoming -> mapOf("window" to "upcoming", "include_owned" to "true", "limit" to "100")
        section == ExploreSection.Releases -> mapOf("days" to "90", "include_owned" to "true", "limit" to "100")
        else -> emptyMap()
    }
    val response = read(section.route, params = params)
    val rows = response.getJSONArray(if (section == ExploreSection.Following) "artists" else "items")
    val notice = when {
        section == ExploreSection.Concerts && response.opt("configured") == false -> "Concert listings aren’t configured on this server."
        upcoming -> "Artists you follow · Up to 100 upcoming releases"
        section == ExploreSection.Releases -> "Artists you follow · Last 90 days · Up to 100 releases"
        else -> ""
    }
    // Some older servers omit paging metadata on the final page. Never
    // replace visible rows with a response for another page or period.
    val next = if (section.chart) {
        if (response.has("range_key")) require(response.opt("range_key") == period.value)
        if (response.has("offset")) require(response.opt("offset") == offset)
        if (response.has("has_more")) require(response.opt("has_more") is Boolean)
        if (response.opt("has_more") == true) {
            val limit = requireNotNull(response.positiveNumber("limit"))
            require(response.has("offset") && limit <= Int.MAX_VALUE - offset)
            offset + limit
        } else null
    } else null
    val items = rows.objects().mapNotNull { it.exploreItem(section) }
    val seen = section.takeIf { !upcoming && items.size == rows.length() && (it == ExploreSection.Releases ||
        (it == ExploreSection.Concerts && response.opt("configured") != false)) }
    return ExplorePage(items, next, notice, seen)
}
