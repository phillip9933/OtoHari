package app.otohari.core

import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

enum class WeeklyTab(val title: InterfaceLabel, val path: String, val limit: Int) {
    Week(InterfaceLabel.ThisWeek, "week", 0), Further(InterfaceLabel.DigFurther, "week/more", 20),
    Later(InterfaceLabel.Later, "later", 40), Past(InterfaceLabel.PastWeeks, "weeks", 8),
    Kept(InterfaceLabel.KeptPicks, "weeks", 8);

    val label get() = AppLanguage.en[title]
}

enum class PastAnswer(val title: InterfaceLabel, vararg val states: String) {
    All(InterfaceLabel.AllAnswers), Kept(InterfaceLabel.PickKept, "asked", "awaiting_approval", "refused", "failed", "arrived"),
    Later(InterfaceLabel.Later, "later"), Passed(InterfaceLabel.PickPassed, "no", "not_now", "not_artist"),
    Known(InterfaceLabel.PickKnown, "known"), Open(InterfaceLabel.PickOpen, "open");

    val label get() = AppLanguage.en[title]
    fun includes(state: String) = this == All || state in states
}

data class PastFilter(val query: String = "", val answer: PastAnswer = PastAnswer.All) {
    val valid get() = query.isBlank() || QuickMusic.searchTerm(query) != null
    val label get() = label(AppLanguage.en)
    fun label(language: AppLanguage) = listOf(language[answer.title], query.trim()).filter(String::isNotEmpty).joinToString(" · ")
}

@ConsistentCopyVisibility
data class WeeklyAlbum internal constructor(
    val title: String, val artist: String, val group: String?, val artistId: String?,
    val local: Pin?, val reason: String, val state: String, val heading: String, internal val requestable: Boolean,
    val weekly: Boolean = false, val plays: Int? = null,
    val place: AlbumPlace? = null, private val allowed: Boolean = true,
    internal val weekKey: String = heading,
    internal val releaseDate: String? = null
) {
    // DN's artist_id on an AlbumRef is a MusicBrainz ID, never a library key.
    val catalogArtist: CatalogArtist? get() = artistId?.takeIf { it.matches(mbid) && artist.isNotBlank() }
        ?.let { CatalogArtist(it, artist.trim(), "", null) }
    // A held album can still need approval. Keep View album available for the request.
    val canOpen get() = place != AlbumPlace.Missing && (local != null || group != null && (state == "arrived" || place != null))
    val playable get() = canOpen && allowed
    internal val membership get() = place?.takeIf { it == AlbumPlace.Server || it == AlbumPlace.Waiting }?.label
    // The shelf gives us an identity, not permission to act on an old answer.
    // A failed refresh or a removed Later item leaves no actionable selection.
    fun confirmedIn(page: WeeklyPage?): WeeklyAlbum? = page?.albums?.firstOrNull { candidate ->
        candidate.weekKey == weekKey && when {
            group != null -> candidate.group == group
            local != null -> candidate.local?.key == local.key
            else -> candidate.group == null && candidate.local == null && candidate.title == title && candidate.artist == artist
        }
    }

    val saved get() = state == "later"
    val canSave get() = group != null && state == "open" && local == null
    val status get() = status(AppLanguage.en)
    fun status(language: AppLanguage): String {
        val answer = when (state) {
            "asked" -> InterfaceLabel.PickRequested
            "awaiting_approval" -> InterfaceLabel.PickPending
            "refused" -> InterfaceLabel.PickRefused
            "failed" -> InterfaceLabel.PickFailed
            "arrived" -> InterfaceLabel.PickArrived
            "later" -> InterfaceLabel.PickSaved
            "no" -> InterfaceLabel.PickPassed
            "known" -> InterfaceLabel.PickAlreadyKnown
            "not_now" -> InterfaceLabel.PickNotNow
            "not_artist" -> InterfaceLabel.PickNotArtist
            else -> null
        }
        val count = plays?.let {
            if (it == 1) language[InterfaceLabel.SingleListen]
            else language[InterfaceLabel.ListenCount].replace("{count}", it.toString())
        }
        return listOfNotNull(membership ?: answer?.let { language[it] }, count).joinToString(" · ")
    }
}

// Past weeks can report an arrival without a local ID. Match only when selected.
suspend fun DroppedNeedle.Session.weeklyPin(album: WeeklyAlbum, forPlayback: Boolean = true): Pin {
    require(album.canOpen)
    if (forPlayback) require(album.playable && libraryAccess?.direct(album.place) != false)
    album.local?.let { return it }
    val group = checkedGroup(album)
    return Pin(Kind.Album, matchedAlbumID(group), album.title, album.artist, seed = RadioSeed(null, group, null, null))
}

/** Resolve the complete album before mutating a queue. Reject a partial or looping server page. */
suspend fun DroppedNeedle.Session.weeklyTracks(album: WeeklyAlbum): List<Track> {
    val pin = weeklyPin(album)
    val songs = mutableListOf<Track>()
    val seen = mutableSetOf<String>()
    var cursor: String? = null
    repeat(10) {
        val page = tracks(false, cursor, source = pin, limit = 100)
        require(page.tracks.isNotEmpty() && page.tracks.all { it.albumId == pin.id })
        songs.addAll(page.tracks)
        val next = page.next ?: return songs
        require(seen.add(next))
        cursor = next
    }
    throw IllegalStateException("Too many album pages")
}

// A one-card "Next Discover pick" is not a full weekly set.
internal fun weekSummary(language: AppLanguage, answered: Int?, total: Int, note: String): String {
    if (total == 0 || answered == null) return note
    val progress = language[InterfaceLabel.WeekAnswered].replace("{count}", "$answered/$total")
    return if (note.isBlank()) progress else "$progress · $note"
}

// Keep each week and pick in first-seen order. A later response replaces the
// entire pick, including access to a local copy that may have changed.
private data class WeeklyRowKey(val group: String? = null, val local: String? = null,
                                val name: Pair<String, String>? = null)

private fun mergedWeeklyAlbums(albums: List<WeeklyAlbum>) = albums.groupBy { it.weekKey }.values.flatMap { week ->
    week.associateBy {
        when {
            it.group != null -> WeeklyRowKey(group = it.group)
            it.local != null -> WeeklyRowKey(local = it.local.id)
            else -> WeeklyRowKey(name = it.artist to it.title)
        }
    }.values
}

data class WeeklyPage(val albums: List<WeeklyAlbum>, val note: String, val next: String?, val updating: Boolean = false) {
    // Refresh the server state before showing a preview's actions. Never use a stale row number.
    fun selected(pick: WeeklyAlbum): WeeklyPage {
        val match = pick.confirmedIn(this)
        return if (match == null) WeeklyPage(emptyList(), "This pick has changed. Open the full list to see current picks.", null, updating)
            else WeeklyPage(listOf(match), "", null, updating)
    }

    fun afterLater(tab: WeeklyTab, group: String, saved: Boolean) = copy(albums = albums.mapNotNull {
        when {
            it.group != group -> it
            !saved && tab == WeeklyTab.Later -> null
            saved && it.canSave -> it.copy(state = "later")
            !saved && it.saved -> it.copy(state = "open")
            else -> it
        }
    })

    // A confirmed action may already be reflected in the page (for example, Save for later).
    fun answered(receipts: Set<String>) = albums.count {
        (it.state.isNotBlank() && it.state != "open") || it.group in receipts
    }

    fun summary(language: AppLanguage, receipts: Set<String>) =
        weekSummary(language, answered(receipts), albums.size, note)

    fun append(page: WeeklyPage) = page.copy(
        albums = mergedWeeklyAlbums(albums + page.albums), note = page.note.ifEmpty { note }
    )
}

private fun JSONObject.stringValue(key: String) = (opt(key) as? String)?.trim().orEmpty()
// DN v3 uses Unix milliseconds. Retain second-based dates from older responses.
private fun weeklyStamp(value: Long): Long? = when (value) {
    in 1L until 100_000_000_000L -> value * 1000
    in 100_000_000_000L..253402300799999L -> value
    else -> null
}

internal fun weeklyDate(value: Long): String {
    val milliseconds = weeklyStamp(value) ?: return ""
    return DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(milliseconds))
}

internal fun weeklyAlbum(row: JSONObject, tab: WeeklyTab, heading: String = "", access: LibraryAccess? = null,
                         weekKey: String = heading): WeeklyAlbum? {
    val album = row.optJSONObject("album") ?: return null
    val title = album.stringValue("title").ifEmpty { return null }
    val artist = album.stringValue("artist_name")
    val group = album.mbid("musicbrainz_id")
    val place = album.place()
    val held = if (place == null) album.opt("in_library") == true else place != AlbumPlace.Missing
    val local = if (held) {
        runCatching { identifier(album.optionalID("local_album_id") ?: album.stringValue("local_id")) }.getOrNull()?.let {
            Pin(Kind.Album, it, title, album.libraryDetail(artist), seed = album.collectionSeed(Kind.Album))
        }
    } else null
    val state = when {
        tab == WeeklyTab.Later -> "later"
        row.stringValue("state").isNotEmpty() -> row.stringValue("state")
        album.opt("requested") == true -> "asked"
        tab == WeeklyTab.Further -> "open"
        else -> ""
    }
    return WeeklyAlbum(title, artist, group, album.mbid("artist_id"), local,
        row.optJSONObject("reason")?.stringValue("line").orEmpty(), state, heading,
        !held && album.opt("requested") == false && album.opt("in_library") == false, tab == WeeklyTab.Week,
        (row.opt("plays") as? Int)?.takeIf { it >= 0 }, place,
        access?.direct(place) ?: (place == null || place == AlbumPlace.Yours), weekKey, album.catalogDate())
}

suspend fun DroppedNeedle.Session.weekly(tab: WeeklyTab, cursor: String? = null, filter: PastFilter = PastFilter(),
                                         language: AppLanguage = AppLanguage.en): WeeklyPage {
    val history = tab == WeeklyTab.Past || tab == WeeklyTab.Kept
    val answer = if (tab == WeeklyTab.Kept) PastAnswer.Kept else filter.answer
    val params = buildMap {
        if (history) {
            require(filter.valid)
            if (answer != PastAnswer.All) put("state", answer.name.lowercase())
            if (filter.query.isNotBlank()) put("q", filter.query.trim())
        }
        if (tab.limit > 0) put("limit", tab.limit.toString())
        if (cursor != null) put("cursor", cursor)
    }
    val data = read("discover/" + tab.path, params = params)
    if (tab == WeeklyTab.Week) {
        val status = data.getString("status")
        // An invalid refresh must not replace a previously usable set with an empty one.
        val set = if (data.isNull("set")) null else data.getJSONObject("set")
        require(status != "ready" || set != null)
        val picks = set?.getJSONArray("picks")
        val albums = picks.objects().mapNotNull { weeklyAlbum(it, tab, access = libraryAccess) }
        require(picks == null || picks.length() == 0 || albums.isNotEmpty())
        val next = weeklyDate(set?.optLong("next_set_at") ?: 0)
        val message = when (status) {
            "being_set_out" -> "Your weekly picks are being prepared."
            "reading_history" -> "DroppedNeedle is reading your listening history."
            "kept_last_week" -> "Showing the previous set while new picks are prepared."
            "nothing_yet" -> language[InterfaceLabel.WeeklyNotReady]
            else -> ""
        }
        val note = listOf(message, set?.stringValue("short_line").orEmpty(),
            if (next.isEmpty()) "" else "Next set $next").filter { it.isNotEmpty() }.joinToString(" · ")
        return WeeklyPage(albums, note, null,
            updating = status == "being_set_out" || status == "reading_history" || status == "kept_last_week")
    }
    val rows = data.getJSONArray("items").objects()
    val albums = if (history) rows.flatMap { week ->
        val start = week.optLong("week_start_at")
        val date = weeklyDate(start)
        val key = weeklyStamp(start)?.toString() ?: date
        week.getJSONArray("picks").objects().mapNotNull { weeklyAlbum(it, tab, date, libraryAccess, key) }
            .filter { answer.includes(it.state) }
    } else rows.mapNotNull { weeklyAlbum(it, tab, access = libraryAccess) }
    val next = (data.opt("next_cursor") as? String)?.takeIf { it.isNotBlank() && it != cursor }
    val record = data.optJSONObject("record")
    val picked = record?.opt("picked") as? Int
    val sampled = record?.opt("sampled") as? Int
    val kept = record?.optJSONObject("answers")?.opt("kept") as? Int
    val note = if (history && picked != null && picked >= 0 && sampled != null && sampled in 0..picked && kept != null && kept in 0..picked)
        language[InterfaceLabel.AllWeeksSummary].replace("{picked}", picked.toString())
            .replace("{sampled}", sampled.toString()).replace("{kept}", kept.toString()) else ""
    return WeeklyPage(mergedWeeklyAlbums(albums), note, next)
}

suspend fun DroppedNeedle.Session.pickReason(album: WeeklyAlbum): PickReason = pickReason(checkedGroup(album))

suspend fun DroppedNeedle.Session.pickReason(pick: Recommendation): PickReason = pickReason(pick.group)

private suspend fun DroppedNeedle.Session.pickReason(id: String): PickReason {
    require(id.matches(mbid))
    val data = read("discover/picks/$id/why")
    require(data.mbid("release_group_mbid") == id)
    val seeds = data.optJSONArray("seeds").objects().map { it.stringValue("name") }.filter { it.isNotEmpty() }.take(5)
    val found = when (data.stringValue("found_by")) {
        "co_listening" -> "Listeners with similar taste"
        "source_pick" -> "Source recommendation"
        "band_link" -> "Related artists"
        "sound" -> "Similar sound"
        else -> ""
    }
    val text = listOf(found, data.optJSONObject("reason")?.stringValue("line").orEmpty(),
        seeds.joinToString(", ")).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "No more details available." }
    val artists = data.optJSONArray("seeds").objects().mapNotNull { it.tasteArtist() }.distinctBy { it.id }
    return PickReason(text, artists)
}

internal fun checkedGroup(album: WeeklyAlbum): String = requireNotNull(album.group).also { require(it.matches(mbid)) }
