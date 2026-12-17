package app.otohari.core

import org.json.JSONObject
import kotlinx.coroutines.ensureActive
import java.util.TimeZone
import java.io.IOException

/** Match DN's seasonal Home ticket. Library still offers every available year. */
fun homeTicketYear(year: Int, month: Int, day: Int): Int? = when {
    month == 12 -> year
    month == 1 && day <= 15 -> year - 1
    else -> null
}

data class YearSummary(val year: Int, val plays: Long, val state: String) {
    val available get() = state != "too_few_plays"
    val partial get() = state == "in_progress"
    val label get() = when {
        !available -> "Too few plays"
        partial -> "So far"
        else -> "Complete"
    }
}

data class YearRank(val title: String, val plays: Long, val artist: String = "", val track: Track? = null,
                    val pin: Pin? = null, val minutes: Long? = null) {
    val cover get() = track?.albumId ?: pin?.takeIf { it.kind == Kind.Album }?.id
}

data class ListeningMonth(val name: String, val plays: Long, val artist: String?, val partial: Boolean)
data class YearMetric(val label: String, val first: Long?, val second: Long?) {
    val difference get() = if (first != null && second != null) first - second else null
}

data class ListeningYear(
    val summary: YearSummary, val zone: String, val through: String?, val minutes: Long?, val unknown: Long,
    val artists: Long, val days: Long, val songs: Long?, val streak: Long?, val streakDates: String?,
    val firstSong: String?, val busiestDay: String?, val busiestMonth: String?, val imports: Boolean,
    val topSongs: List<YearRank>, val topArtists: List<YearRank>, val albums: List<YearRank>,
    val genres: List<YearRank>, val estimatedGenres: Boolean, val months: List<ListeningMonth>,
    val newCount: Long?, val discoveries: List<YearRank>, val firstDiscovery: String?
) {
    val tracks get() = if (summary.available) topSongs.mapNotNull { it.track }.distinctBy { it.id } else emptyList()
    fun compare(other: ListeningYear) = buildList {
        add(YearMetric("Song plays", summary.plays, other.summary.plays))
        if (!summary.available || !other.summary.available) return@buildList
        add(YearMetric("Estimated minutes", minutes, other.minutes))
        add(YearMetric("Artists", artists, other.artists))
        add(YearMetric("Listening days", days, other.days))
        add(YearMetric("Longest streak", streak, other.streak))
        val complete = months.zip(other.months).takeWhile { !it.first.partial && !it.second.partial }
        if (complete.size in 1..11) add(YearMetric("Plays through " + complete.last().first.name,
            complete.sumOf { it.first.plays }, complete.sumOf { it.second.plays }))
    }
}

private fun JSONObject.countOf(key: String) = opt(key).yearCount()
private fun Any?.yearCount() = (this as? Number)?.toDouble()
    ?.takeIf { it in 0.0..9007199254740991.0 && it % 1 == 0.0 }?.toLong()
private fun JSONObject.label(key: String) = (opt(key) as? String)?.trim()?.take(512).orEmpty()
private fun JSONObject.local(key: String) = (opt(key) as? String)?.takeIf {
    it.length in 1..256 && it.none { c -> c.isWhitespace() || c.isISOControl() || c in "?#" } &&
        runCatching { identifier(it) }.isSuccess
}

private fun JSONObject.summary(): YearSummary? {
    val year = countOf("year")?.takeIf { it in 1..9999 } ?: return null
    val state = label("state").takeIf { it in listOf("complete", "in_progress", "too_few_plays") } ?: return null
    return YearSummary(year.toInt(), countOf("plays") ?: return null, state)
}

suspend fun DroppedNeedle.Session.listeningYears(zone: String = TimeZone.getDefault().id): List<YearSummary>? {
    val reply = mutate("GET", listOf("me", "year-in-review"), query = mapOf("zone" to zone))
    if (reply.status in listOf(404, 405, 501)) return null
    if (reply.status != 200) throw IOException()
    val rows = reply.json().getJSONArray("years")
    return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.summary() }
        .distinctBy { it.year }.sortedByDescending { it.year }.take(50)
}

private val monthNames = listOf("January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December")
private fun JSONObject.date(key: String, year: Int): String? {
    val value = label(key)
    if (!value.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) || value.take(4).toInt() != year) return null
    val month = value.substring(5, 7).toInt()
    val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    val end = when (month) {
        2 -> if (leap) 29 else 28
        4, 6, 9, 11 -> 30
        in 1..12 -> 31
        else -> return null
    }
    return value.takeIf { value.takeLast(2).toInt() in 1..end }
}

private fun JSONObject.ranking(key: String, kind: Kind): List<YearRank> {
    val rows = optJSONArray(key) ?: return emptyList()
    return (0 until minOf(rows.length(), if (kind == Kind.Genre) 5 else 10)).mapNotNull { i ->
        val row = rows.optJSONObject(i) ?: return@mapNotNull null
        val title = row.label("name").ifBlank { return@mapNotNull null }
        val plays = row.countOf("plays") ?: return@mapNotNull null
        val artist = row.label("artist_name")
        val id = row.local("id")
        val file = if (kind == Kind.Track && id != null && (row.isNull("copy") || row.opt("copy") == "plays"))
            Track(id, title, artist, row.label("album_name"), row.local("album_id").orEmpty()) else null
        val link = if (kind in listOf(Kind.Artist, Kind.Album) && id != null) Pin(kind, id, title, artist) else null
        YearRank(title, plays, artist, file, link, row.countOf("listened_ms")?.let { (it + 30000) / 60000 })
    }
}

suspend fun DroppedNeedle.Session.listeningYear(year: Int, zone: String = TimeZone.getDefault().id): ListeningYear {
    require(year in 1..9999)
    val data = read("me/year-in-review", year.toString(), mapOf("zone" to zone))
    val summary = requireNotNull(data.summary()).also { require(it.year == year) }
    val end = data.date("last_day", year)
    val cutoff = if (summary.partial) end?.substring(5, 7)?.toInt() ?: 0 else 12
    val counts = data.optJSONArray("months")
    val leaders = data.optJSONArray("month_artists")?.takeIf { it.length() == 12 }
    val months = if (summary.available && counts?.length() == 12) (0 until cutoff).mapNotNull { i ->
        val count = counts.opt(i).yearCount() ?: return@mapNotNull null
        ListeningMonth(monthNames[i], count, leaders?.optJSONObject(i)?.label("name")?.ifBlank { null },
            summary.partial && i + 1 == cutoff)
    }.takeIf { it.size == cutoff }.orEmpty() else emptyList()
    val unknown = requireNotNull(data.countOf("plays_without_length"))
    val ms = requireNotNull(data.countOf("listened_ms"))
    val minutes = if (summary.plays > 0 && unknown >= summary.plays) null else (ms + 30000) / 60000
    val streak = data.optJSONObject("longest_streak")
    val dates = streak?.let {
        val from = it.date("first_day", year) ?: return@let null
        val to = it.date("last_day", year) ?: return@let null
        "$from – $to"
    }
    val first = data.optJSONObject("first_play")?.let {
        listOf(it.label("song"), it.label("artist")).filter(String::isNotEmpty).joinToString(" · ").ifEmpty { null }
    }
    val peak = data.optJSONObject("busiest_day")?.let {
        val date = it.date("date", year) ?: return@let null
        val plays = it.countOf("plays") ?: return@let null
        "$date · $plays plays"
    }
    val best = data.optJSONObject("busiest_month")?.let {
        val index = it.countOf("month")?.takeIf { n -> n in 1..12 } ?: return@let null
        val plays = it.countOf("plays") ?: return@let null
        monthNames[index.toInt()-1] + " · $plays plays"
    }
    val new = data.optJSONObject("new_artists")
    val discovery = new?.optJSONObject("first")?.let {
        val name = it.optJSONObject("artist")?.label("name")?.ifBlank { null } ?: return@let null
        "$name · " + (it.date("date", year) ?: return@let null)
    }
    return ListeningYear(summary, data.label("zone"), end, minutes, unknown,
        requireNotNull(data.countOf("artists")), requireNotNull(data.countOf("days_played")), data.countOf("songs"),
        streak?.countOf("days")?.takeIf { it > 0 }, dates, first, peak, best, data.opt("includes_listens") == true,
        data.ranking("top_songs", Kind.Track), data.ranking("top_artists", Kind.Artist),
        data.ranking("top_albums", Kind.Album), data.ranking("top_genres", Kind.Genre), !data.has("top_genres"),
        months, new?.countOf("count"), new?.ranking("artists", Kind.Artist).orEmpty(), discovery)
}

/** Older DN servers omit genre rankings. Use exact library copies, never a title match. */
suspend fun DroppedNeedle.Session.yearEstimates(review: ListeningYear): ListeningYear {
    if (!review.estimatedGenres || !review.summary.available) return review
    val tags = mutableMapOf<String, YearRank>()
    val seconds = mutableMapOf<String, Double>()
    for (track in review.tracks.filter { it.albumId.isNotBlank() }) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val row = try { trackDetails(track) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: SessionExpired) { throw e }
            catch (_: Exception) { null } ?: continue
        if (row.opt("album_id") != track.albumId) continue
        val plays = review.topSongs.first { it.track == track }.plays
        val name = java.text.Normalizer.normalize(row.label("genre"), java.text.Normalizer.Form.NFC)
            .replace(Regex("[\\s\\p{Z}]+"), " ")
        if (name.isNotBlank()) {
            val key = name.lowercase()
            val old = tags[key] ?: YearRank(name, 0)
            tags[key] = old.copy(plays = old.plays + plays)
        }
        val artist = row.local("artist_id") ?: continue
        val duration = (row.opt("duration_seconds") as? Number)?.toDouble() ?: continue
        if (duration > 0) seconds[artist] = (seconds[artist] ?: 0.0) + duration * plays
    }
    return review.copy(genres = tags.values.sortedWith(compareByDescending<YearRank> { it.plays }.thenBy { it.title }).take(5),
        topArtists = review.topArtists.map { rank ->
            val total = seconds[rank.pin?.id] ?: return@map rank
            rank.copy(minutes = rank.minutes ?: (total / 60).takeIf { it in 0.0..9007199254740991.0 }?.let { Math.round(it) })
        })
}
