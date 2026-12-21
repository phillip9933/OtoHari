package app.otohari.core

/** Keys are local preferences. A translated or server-supplied title is never an identifier. */
enum class DiscoverBlock(val key: String, val title: String, val section: Boolean = false, val preview: HomeShelf? = null) {
    Week("weekly_set", "This week"), Further("further", "Dig further"), Later("later", "Later"),
    Past("past_weeks", "Past weeks"), ByEar("sound_bench", "By ear"), Taste("taste", "Your taste"),
    Charts("charts", "Charts & following"), Year("year", "Your Year"), Requests("requests", "Requests"),
    Settings("weekly_settings", "Weekly settings"), Playlist("playlist_discovery", "For a playlist"),
    Suggestions("suggestions", "Recommendations", true), Releases("new_from_your_artists", "New from your artists", true),
    Gaps("gaps_in_your_artists", "Gaps in artists you collect", true), Albums("from_your_shelves", "From your library", true),
    Mixes("daily_mixes", "Daily mixes", true), Stations("radio_sections", "Radio stations", true),
    Genres("genre_list", "Genres", true),
    Anniversaries("anniversaries", "Milestone anniversaries", true),
    Told(HomeShelf.Told.key, HomeShelf.Told.title, true, HomeShelf.Told),
    Groups(HomeShelf.Groups.key, HomeShelf.Groups.title, true, HomeShelf.Groups),
    NextPick(HomeShelf.NextPick.key, HomeShelf.NextPick.title, true, HomeShelf.NextPick),
    WeekPreview("preview_week", "This week", true, HomeShelf.Week),
    FurtherPreview("preview_further", "Dig further", true, HomeShelf.Further),
    LaterPreview("preview_later", "Later", true, HomeShelf.Later),
    PastPreview("preview_past", "Past weeks", true, HomeShelf.Past),
    KeptPreview("preview_kept", "Kept picks", true, HomeShelf.Kept),
    Following("following", "Followed artists", true, HomeShelf.Following),
    FollowedReleases("releases", "Releases from followed artists", true, HomeShelf.FollowedReleases),
    Concerts("concerts", "Upcoming concerts", true, HomeShelf.Concerts),
    PopularMonth("popular_month", HomeShelf.PopularMonth.title, true, HomeShelf.PopularMonth),
    TrendingMonth("trending_month", HomeShelf.TrendingMonth.title, true, HomeShelf.TrendingMonth),
    TopMonth("top_month", HomeShelf.TopMonth.title, true, HomeShelf.TopMonth),
    Exploration(HomeShelf.Exploration.key, HomeShelf.Exploration.title, true),
    Deck(HomeShelf.Deck.key, HomeShelf.Deck.title, true),
    Fresh(HomeShelf.Fresh.key, HomeShelf.Fresh.title, true),
    NewFollowed(HomeShelf.NewFollowed.key, HomeShelf.NewFollowed.title, true),
    TopPicks(HomeShelf.TopPicks.key, HomeShelf.TopPicks.title, true),
    Lounge(HomeShelf.Lounge.key, HomeShelf.Lounge.title, true),
    Because(HomeShelf.Because.key, HomeShelf.Because.title, true),
    MoreArtists(HomeShelf.MoreArtists.key, HomeShelf.MoreArtists.title, true),
    GenrePicks(HomeShelf.GenrePicks.key, HomeShelf.GenrePicks.title, true),
    Essentials(HomeShelf.Essentials.key, HomeShelf.Essentials.title, true),
    Unexplored(HomeShelf.Unexplored.key, HomeShelf.Unexplored.title, true),
    Worldwide(HomeShelf.Worldwide.key, HomeShelf.Worldwide.title, true),
    Scrobbles(HomeShelf.Scrobbles.key, HomeShelf.Scrobbles.title, true),
    WeeklyArtists(HomeShelf.WeeklyArtists.key, HomeShelf.WeeklyArtists.title, true),
    WeeklyAlbums(HomeShelf.WeeklyAlbums.key, HomeShelf.WeeklyAlbums.title, true);

    fun label(language: AppLanguage): String {
        val key = when (this) {
            Week, WeekPreview -> InterfaceLabel.ThisWeek
            Further, FurtherPreview -> InterfaceLabel.DigFurther
            Later, LaterPreview -> InterfaceLabel.Later
            Past, PastPreview -> InterfaceLabel.PastWeeks
            KeptPreview -> InterfaceLabel.KeptPicks
            ByEar -> InterfaceLabel.DiscoverByEar
            Taste -> InterfaceLabel.DiscoverTaste
            Charts -> InterfaceLabel.DiscoverCharts
            Year -> InterfaceLabel.DiscoverYear
            Requests -> InterfaceLabel.Requests
            Settings -> InterfaceLabel.DiscoverSettings
            Playlist -> InterfaceLabel.DiscoverPlaylist
            Mixes -> InterfaceLabel.DiscoverDaily
            Stations -> InterfaceLabel.DiscoverRadio
            Genres -> InterfaceLabel.NavGenres
            Following -> InterfaceLabel.DiscoverFollowing
            FollowedReleases -> InterfaceLabel.DiscoverReleases
            Concerts -> InterfaceLabel.DiscoverConcerts
            Suggestions -> InterfaceLabel.DiscoverSuggestions
            Gaps -> InterfaceLabel.DiscoverGaps
            Albums -> InterfaceLabel.DiscoverFromLibrary
            Anniversaries -> InterfaceLabel.DiscoverAnniversaries
            Releases -> InterfaceLabel.NewFromArtists
            else -> return (preview ?: recommendation)?.label(language) ?: title
        }
        return language[key]
    }

    val recommendation get() = ShelfCategory.Recommendations.shelves.firstOrNull { it.key == key }

    val displayKey get() = "discover.$key"
    companion object {
        val defaults = entries.filterNot { it.preview != null || (it != Gaps && it.recommendation != null) || it in listOf(Further, Past, Playlist, Anniversaries) }
        fun forPick(pick: Pick) = when (pick.pin.kind) {
            Kind.Mix -> Mixes
            Kind.Radio -> Stations
            Kind.Genre -> Genres
            else -> if (pick.anniversary) Anniversaries else Albums
        }
    }
}

class DiscoverRow(val block: DiscoverBlock, val title: String, val rows: List<Pick> = emptyList(),
                  val guides: List<DiscoverGuide> = emptyList(), groupKey: String = title) {
    val id = block.displayKey + if (block == DiscoverBlock.Albums) ":$groupKey" else ""
}

@ConsistentCopyVisibility
data class DiscoverLayout private constructor(
    private val keys: List<String>, val displays: Map<DiscoverBlock, ShelfDisplay>,
    val titles: Map<DiscoverBlock, String> = emptyMap()
) {
    constructor() : this(DiscoverBlock.defaults.map { it.key }, emptyMap())
    val visible = keys.mapNotNull { id -> DiscoverBlock.entries.find { it.key == id } }
    val shortcuts = visible.filterNot { it.section }
    val sections = visible.filter { it.section }
    val order get() = keys.joinToString(",")

    fun label(block: DiscoverBlock, language: AppLanguage, editor: Boolean = false): String {
        titles[block]?.let { return it }
        val base = block.label(language)
        return if (editor && block.preview?.weekly != null) "$base ${language[InterfaceLabel.DiscoverPreview]}" else base
    }

    fun named(names: Map<DiscoverBlock, String>) = copy(titles = names.mapNotNull { (block, raw) ->
        HomeLayout.cleanTitle(raw)?.let { block to it }
    }.toMap())

    fun renamed(block: DiscoverBlock, title: String) = named(titles + (block to title))

    internal fun replacingVisible(blocks: List<DiscoverBlock>): DiscoverLayout {
        val next = blocks.map { it.key } + keys.filterNot { key -> visible.any { it.key == key } }
        require(blocks.isNotEmpty() && next.size <= 128)
        return copy(keys = next)
    }

    fun toggle(block: DiscoverBlock) = copy(keys = if (block in visible) keys - block.key else keys + block.key)
    fun move(block: DiscoverBlock, by: Int): DiscoverLayout {
        val choices = if (block.section) sections else shortcuts
        val index = choices.indexOf(block)
        if (index < 0 || by !in listOf(-1, 1)) return this
        val other = choices.getOrNull(index + by) ?: return this
        val next = keys.toMutableList()
        next[keys.indexOf(other.key)] = block.key
        next[keys.indexOf(block.key)] = other.key
        return copy(keys = next)
    }
    fun style(block: DiscoverBlock, display: ShelfDisplay?) = if (!block.section) this else
        copy(displays = if (display == null) displays - block else displays + (block to display))

    // DN 3.1 returns the shelf in Discover. Newer servers return it on Home.
    fun needsAnniversaries(picks: List<Pick>) = DiscoverBlock.Anniversaries in sections && picks.none { it.anniversary }

    fun rows(picks: List<Pick>, guides: List<DiscoverGuide>, extras: HomePicks = HomePicks(),
             onDemand: Boolean = false, phone: Boolean = false): List<DiscoverRow> {
        // Older servers can supply Top picks without a registry. Treat it as an album shelf
        // on the uncustomized phone board so its local albums are not also listed below.
        val order = if (phone && this == DiscoverLayout() && guides.any { it.block == DiscoverBlock.TopPicks })
            listOf(DiscoverBlock.TopPicks) + sections else sections
        val enabled = order.toSet()
        // A chosen chart already links to its owned entries. Keep unrelated library shortcuts.
        val covered = guides.asSequence().filter {
            it.station == null && it.block in enabled && it.block.recommendation != null
        }.flatMap { it.items }.mapNotNull {
            it.local?.key ?: it.album?.albumID?.let { id -> Pin(Kind.Album, id, "").key }
        }.toSet()
        val local = picks.filterNot { !it.anniversary && it.pin.key in covered }.groupBy(DiscoverBlock::forPick)
        val suggestions = guides.filter {
            it.station == null && (it.block != DiscoverBlock.Deck || it.block in enabled) && (!it.localOnly || it.block in enabled)
        }.groupBy {
            if (it.block.recommendation != null && it.block != DiscoverBlock.Gaps && it.block !in enabled)
                DiscoverBlock.Suggestions else it.block
        }
        return buildList {
            for (block in order) {
                if (block == DiscoverBlock.Anniversaries) {
                    val albums = local[block] ?: extras.anniversaries
                    if (onDemand || albums.isNotEmpty())
                        add(DiscoverRow(block, titles[block] ?: block.title, albums))
                    continue
                }
                val items = local[block].orEmpty()
                val cards = suggestions[block].orEmpty()
                if (block == DiscoverBlock.Albums) {
                    val groups = items.groupBy { it.shelf.ifBlank { block.title } }
                    for ((title, group) in groups) {
                        val label = titles[block]?.let { if (groups.size == 1) it else "$it · $title" }
                        add(DiscoverRow(block, label ?: title, group, groupKey = title))
                    }
                } else if (block.preview != null || items.isNotEmpty() || cards.isNotEmpty()) add(DiscoverRow(block, titles[block] ?: block.title, items, cards))
            }
        }
    }

    companion object {
        fun restore(order: String?, style: (DiscoverBlock) -> String? = { null }): DiscoverLayout {
            val ids = order?.split(',')?.filter { it.matches(Regex("[a-z0-9_-]{1,64}")) }?.distinct().orEmpty()
            val valid = ids.size <= 128 && ids.any { id -> DiscoverBlock.entries.any { it.key == id } }
            val displays = DiscoverBlock.entries.filter { it.section }.mapNotNull { block ->
                ShelfDisplay.decode(style(block))?.let { block to it }
            }.toMap()
            return DiscoverLayout(if (valid) ids else DiscoverBlock.defaults.map { it.key }, displays)
        }
    }
}
