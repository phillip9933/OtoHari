package app.otohari.core

/** Share the file index across shelves. Optional parent matches use the last complete DN order. */
class FilteredDownloads internal constructor(
    val name: String, private val ids: List<String>, private val files: Map<String, Track>, val note: String,
    val grouped: LibraryContents? = null
) {
    val count get() = ids.size
    fun songs() = ids.map(files::getValue)
    fun preview(limit: Int) = grouped?.picks?.take(limit) ?: ids.take(limit).map { Pick(files.getValue(it).pin(), name) }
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
private class SavedRule(private val rules: SmartRules) {
    private val children = rules.groups.map(::SavedRule)
    private val terms = rules.extras.filterKeys { it.textField != null }.mapValues { DownloadSearch.fold(it.value.trim()) }
    private val formats = (rules.extras[Condition.Formats] ?: rules.extras[Condition.Without])
        ?.lowercase()?.split(',')?.toSet().orEmpty()

    fun matches(track: Track, favorite: Int?, rating: Int): Boolean? = with(rules) {
        var missing = false
        if (filter.favorites && (favorite == 1) == any) return any
        if (filter.rating > 0) {
            val match = if (filter.atMost) rating in 1..filter.rating else rating >= filter.rating
            if (match == any) return any
        }
        if (filter.encoding != Encoding.Any) {
            if (track.format == null) missing = true
            else if (((track.format in lossless) == (filter.encoding == Encoding.Lossless)) == any) return any
        }
        for ((field, value) in extras) {
            val match = when (field) {
                Condition.Query -> track.containsText(value.trim())
                Condition.Genre -> track.seed?.genre?.equals(value.trim(), true) == true
                Condition.NotGenre -> track.seed?.genre?.equals(value.trim(), true) == false
                Condition.NotFavorite -> favorite == 0
                Condition.ExactRating -> rating == value.toInt()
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
    val test = SavedRule(rules)
    val text = query.trim()
    val filter = rules.filter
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
        (!favoritesOnly || favorite == 1) && track.containsText(text) &&
            (test.matches(track, favorite, ledger[track.id, FeedbackField.Rating]?.value ?: 0) ?: unknown(track.id))
    }.sortedWith(if (filter.descending && filter.sort != TrackSort.Default) order.reversed() else order).map { it.id }
}
