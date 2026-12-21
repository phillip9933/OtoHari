package app.otohari.core

/** Share the file index across shelves. Optional parent matches use the last complete DN order. */
class FilteredDownloads internal constructor(
    val name: String, private val ids: List<String>, private val files: Map<String, Track>, val note: InterfaceLabel?,
    val grouped: LibraryContents? = null
) {
    val count get() = ids.size
    fun songs() = ids.map(files::getValue)
    fun preview(limit: Int) = grouped?.picks?.take(limit) ?: ids.take(limit).map { Pick(files.getValue(it).pin(), name) }
}

// Sort the parent rows, never the songs within an album. All-artist views
// may contain the same song under several credits, so flatten only once.
internal fun FilteredSection.localParents(parents: List<Pick>, files: Map<String, Track>): FilteredDownloads {
    val text = DownloadSearch.fold(query.trim())
    val rows = parents.filter { pick ->
        text.isEmpty() || DownloadSearch.fold(pick.pin.title).contains(text) ||
            DownloadSearch.fold(pick.pin.detail).contains(text)
    }
    val byName = compareBy<Pick>({ it.pin.title.lowercase() }, { it.pin.key })
    val sorted = when (order) {
        SectionOrder.Name -> rows.sortedWith(byName)
        SectionOrder.Artist -> rows.sortedWith(compareBy<Pick> { it.pin.detail.lowercase() }.then(byName))
        else -> rows.map { pick ->
            val value = when (order) {
                SectionOrder.Year -> pick.tracks.firstNotNullOfOrNull { it.year }?.toDouble() ?: 0.0
                SectionOrder.Added -> pick.tracks.mapNotNull { it.dateAdded }.maxOrNull() ?: 0.0
                else -> pick.tracks.map { it.albumId.ifEmpty { it.album } }.distinct().size.toDouble()
            }
            pick to value
        }.sortedWith(compareBy<Pair<Pick, Double>> { it.second }.thenComparator { a, b ->
            byName.compare(a.first, b.first)
        }).map { it.first }
    }
    val picks = if (rules.filter.descending) sorted.asReversed() else sorted
    val ids = picks.asSequence().flatMap { it.tracks.asSequence() }.map { it.id }.distinct().toList()
    val note = if (ids.isEmpty()) InterfaceLabel.SavedNoMatches else null
    return FilteredDownloads(name, ids, files, note, LibraryContents(picks, note = note))
}

internal fun SmartRules.canEvaluateSaved(): Boolean =
    filter.sort != TrackSort.Plays &&
        extras.keys.all { it.textField != null || it == Condition.Genre || it == Condition.NotGenre || it == Condition.NotFavorite ||
            it == Condition.Query || it == Condition.ExactRating || it == Condition.Year ||
            it == Condition.From || it == Condition.Through || it == Condition.Formats || it == Condition.Without } && groups.all { it.canEvaluateSaved() }

private fun Track.containsText(text: String) = text.isBlank() || title.contains(text, true) ||
    artist.contains(text, true) || album.contains(text, true) || albumArtistName?.contains(text, true) == true

private val lossless = LOSSLESS_FORMATS.split(',').toSet()

// Unknown source tags are different from a negative match. Resolve a group
// immediately on any true (OR) or any false (AND), even with missing siblings.
private class SavedRule(private val rules: SmartRules, private val checkMissing: Boolean) {
    private val children = rules.groups.map { SavedRule(it, checkMissing) }
    private val terms = rules.extras.filterKeys { it.textField != null }.mapValues { DownloadSearch.fold(it.value.trim()) }
    private val formats = (rules.extras[Condition.Formats] ?: rules.extras[Condition.Without])
        ?.lowercase()?.split(',')?.toSet().orEmpty()

    private fun missingTag(): Boolean? = if (checkMissing) null else false

    fun matches(track: Track, favorite: Int?, rating: Int?): Boolean? = with(rules) {
        var missing = false
        if (filter.favorites) {
            if (checkMissing && favorite == null) missing = true
            else if ((favorite == 1) == any) return any
        }
        if (filter.rating > 0) {
            if (rating == null) missing = true
            else if ((if (filter.atMost) rating in 1..filter.rating else rating >= filter.rating) == any) return any
        }
        if (filter.encoding != Encoding.Any) {
            if (track.format == null) missing = true
            else if (((track.format in lossless) == (filter.encoding == Encoding.Lossless)) == any) return any
        }
        for ((field, value) in extras) {
            val match = when (field) {
                Condition.Query -> track.containsText(value.trim())
                Condition.Genre -> track.seed?.genre?.equals(value.trim(), true) ?: missingTag()
                Condition.NotGenre -> track.seed?.genre?.equals(value.trim(), true)?.not() ?: missingTag()
                Condition.NotFavorite -> favorite?.let { it == 0 } ?: missingTag()
                Condition.ExactRating -> rating?.let { it == value.toInt() }
                Condition.From -> track.year?.let { it >= value.toInt() }
                Condition.Through -> track.year?.let { it <= value.toInt() }
                Condition.Year -> track.year?.let { it == value.toInt() }
                Condition.Formats -> track.format?.let { it in formats }
                Condition.Without -> track.format?.let { it !in formats }
                else -> when (field.textField) {
                    "title" -> field.matchesText(track.title, terms.getValue(field))
                    "artist_name" -> field.matchesText(track.artist, terms.getValue(field))
                    "album_title" -> field.matchesText(track.album, terms.getValue(field))
                    else -> false
                }
            }
            if (match == any) return any
            if (match == null) missing = true
        }
        for (child in children) {
            val match = child.matches(track, favorite, rating)
            if (match == any) return any
            if (match == null) missing = true
        }
        if (missing) null else !any || count == 0
    }
}

internal fun FilteredSection.savedIDs(tracks: List<Track>, ledger: FeedbackLedger, unknown: (String) -> Boolean): List<String> {
    return rules.savedIDs(tracks, ledger, query, favoritesOnly, checkMissing = false, unknown = unknown)
}

internal fun SmartRules.savedIDs(tracks: List<Track>, ledger: FeedbackLedger, query: String,
                                favoritesOnly: Boolean, checkMissing: Boolean, unknown: (String) -> Boolean): List<String> {
    val test = SavedRule(this, checkMissing)
    val text = query.trim()
    val byTitle = compareBy<Track>({ it.title.lowercase() }, { it.id })
    val order = when (filter.sort) {
        TrackSort.Added -> compareBy<Track> { it.dateAdded ?: 0.0 }.then(byTitle)
        TrackSort.Artist -> compareBy<Track> { it.artist.lowercase() }.then(byTitle)
        TrackSort.Album -> compareBy<Track>({ it.album.lowercase() }, { it.discNumber ?: 1 },
            { it.trackNumber ?: Int.MAX_VALUE }).then(byTitle)
        else -> byTitle
    }
    return tracks.filter { track ->
        val favorite = ledger[track.id, FeedbackField.Favorite]?.value
        if (favoritesOnly && favorite != 1 && (favorite != null || !checkMissing)) return@filter false
        if (!track.containsText(text)) return@filter false
        val rating = ledger[track.id, FeedbackField.Rating]?.value
        val result = test.matches(track, favorite, if (checkMissing) rating else rating ?: 0)
        when {
            result == false -> false
            result == null || favoritesOnly && favorite == null -> unknown(track.id)
            else -> true
        }
    }.sortedWith(if (filter.descending && filter.sort != TrackSort.Default) order.reversed() else order).map { it.id }
}
