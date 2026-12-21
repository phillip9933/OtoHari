package app.otohari.core

import org.json.JSONObject

/** Preview the selected profile's first page without treating catalog IDs as playable library IDs. */
class DiscoveryCard internal constructor(
    val title: String, val subtitle: String, val tile: String?,
    val weekly: WeeklyAlbum? = null, val guide: DiscoverGuide? = null, val preference: String? = null
) {
    // A weekly set can change while details are open. Prefer a stable ID over
    // the old position, including when an unowned release arrives in the library.
    internal val focusID: String? get() = weekly?.let { pick ->
        val id = pick.group?.let { "group:$it" } ?: pick.local?.let { "album:" + it.id }
        id?.let { pick.heading + ":" + it }
    } ?: preference ?: suggestion?.let { item ->
        // A chart song can link to an album shared by several cards.
        // Use the recording itself, never the cover or the parent album.
        item.song?.recording?.let { "recording:$it" }
            ?: item.album?.group?.let { "group:$it" }
            ?: item.album?.albumID?.let { "album:$it" }
            ?: item.artist?.let { "artist:" + it.id }
            ?: item.local?.takeIf { it.kind == Kind.Artist || it.kind == Kind.Genre }?.key
    }

    fun returnKey(index: Int) = "card:$index:" + focusID.orEmpty()

    private val suggestion get() = guide?.items?.singleOrNull()
    val matchNote get() = weekly?.reason?.takeIf(String::isNotBlank) ?: suggestion?.let { item ->
        listOfNotNull(item.matchPercent?.let { "$it% match" }, item.note.takeIf { it.isNotBlank() })
            .joinToString(" · ").ifBlank { null }
    }
    val sample: CatalogItem? get() {
        if (weekly != null) return weekly.sampleItem()
        val pick = suggestion ?: return null
        if (pick.local != null) return null
        return pick.trackPreview ?: pick.album?.takeIf { !pick.hasLibraryAlbum && it.albumID == null && !it.owned && it.sample.artist.isNotBlank() }?.sample
    }
}

fun List<DiscoveryCard>.returnIndex(key: String, capacity: Int): Int? {
    if (!key.startsWith("card:") || isEmpty() || capacity <= 0) return null
    val token = key.removePrefix("card:")
    val count = minOf(size, capacity)
    val before = token.substringBefore(':').toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val fallback = minOf(before, count - 1)
    val id = token.substringAfter(':', "")
    if (id.isEmpty() || this[fallback].focusID == id) return fallback
    return (0 until count).firstOrNull { this[it].focusID == id } ?: fallback
}

class DiscoveryPreview internal constructor(
    val cards: List<DiscoveryCard>, val note: String, private val weekAnswered: Int? = null,
    val weeklyRefresh: WeeklyRefresh? = null
) {
    // The display may show only the first few cards. Count the complete set.
    fun summary(language: AppLanguage) = weekSummary(language, weekAnswered, cards.size, note)
}

/** A tile opens its own details. View all retains the original chart, reasons and order. */
fun DiscoverGuide.preview(capacity: Int): DiscoveryPreview {
    val cards = items.take(capacity).map {
        DiscoveryCard(it.title, it.subtitle, it.tile, guide = DiscoverGuide(title, listOf(it), block = block))
    }
    return DiscoveryPreview(cards, notice)
}

/** The server chooses the first unanswered album. Never infer it from the set order. */
internal fun nextDiscoverPick(home: JSONObject, access: LibraryAccess? = null): DiscoveryPreview {
    val preview = home.optJSONObject("discover_preview")
    val row = preview?.optJSONObject("next")
    val album = row?.let { weeklyAlbum(it, WeeklyTab.Week, access = access) }
    if (album == null) {
        val date = weeklyDate(preview?.optLong("next_set_at") ?: 0L)
        return DiscoveryPreview(emptyList(), if (date.isEmpty()) "No new pick right now." else "Next set $date")
    }
    val tile = album.local?.let { "album:" + it.id } ?: album.group?.let { "group:$it" }
    val why = (row.opt("reason") as? String)?.trim().orEmpty()
    val subtitle = listOfNotNull(album.artist, album.membership).filter(String::isNotBlank).joinToString(" · ")
    return DiscoveryPreview(listOf(DiscoveryCard(album.title, subtitle, tile, weekly = album)), why)
}

internal suspend fun DroppedNeedle.Session.discoveryPreview(shelf: HomeShelf, period: ChartPeriod = ChartPeriod.Month): DiscoveryPreview {
    if (shelf == HomeShelf.Told) {
        val page = discoverChoices()
        return DiscoveryPreview(page.items.map {
            DiscoveryCard(it.title, it.subtitle.ifBlank { it.section }, it.tile, preference = it.key)
        }, page.note)
    }
    if (shelf == HomeShelf.Groups) {
        val taste = discoverTaste()
        return DiscoveryPreview(taste.groups.map {
            val anchor = it.anchor ?: it.artists.firstOrNull()?.id
            DiscoveryCard(it.name, it.shareLabel,
                anchor?.let { id -> "artist:$id" }, preference = anchor)
        }, if (taste.updating) "Your recommendations are updating." else "")
    }
    shelf.weekly?.let { tab ->
        val page = weekly(tab)
        return page.shelfPreview(tab)
    }
    val page = explore(requireNotNull(shelf.explore), period)
    return DiscoveryPreview(page.items.map {
        DiscoveryCard(it.title, it.subtitle, it.tile, guide = DiscoverGuide(shelf.titleFor(period), listOf(it)))
    }, page.notice)
}

internal fun WeeklyPage.shelfPreview(tab: WeeklyTab): DiscoveryPreview {
    val cards = albums.map { album ->
        val detail = listOf(album.artist, album.status, album.heading).filter { it.isNotBlank() }.joinToString(" · ")
        val tile = album.local?.let { "album:" + it.id } ?: album.group?.let { "group:$it" }
        DiscoveryCard(album.title, detail, tile, weekly = album)
    }
    return DiscoveryPreview(cards, note, if (tab == WeeklyTab.Week) answered(emptySet()) else null,
        if (updating) WeeklyRefresh() else null)
}
