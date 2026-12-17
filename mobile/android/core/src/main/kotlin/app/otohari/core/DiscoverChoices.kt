package app.otohari.core

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.IOException

// DN rejects special-purpose MusicBrainz identities, even if they have a catalog page.
private val placeholders = setOf(
    "89ad4ac3-39f7-470e-963a-56509c546377", "125ec42a-7229-4250-afc5-e057484327fe",
    "f731ccc4-e22a-43af-a747-64213329e088", "9be7f096-97ec-4615-8957-8d40b5dcbc41",
    "eec63d3c-3b81-4ad4-b1e4-7c147d4d2b61", "33cf029c-63b0-41a0-9855-be2a3665fb3b",
    "314e1c25-dde7-4e4d-b2f4-0a7b9f7c56dc"
)
val CatalogArtist.canLove get() = id !in placeholders

@ConsistentCopyVisibility
data class LovedArtist internal constructor(val id: String, val name: String, private val statedAt: Long)

class LovedArtists internal constructor(val items: List<LovedArtist>, val limit: Int) {
    val full get() = items.size >= limit
    operator fun get(id: String) = items.singleOrNull { it.id == id }
}

private fun JSONObject.lovedArtist(): LovedArtist {
    val id = requireNotNull(mbid("artist_mbid"))
    val name = (get("artist_name") as String).trim()
    val time = get("stated_at")
    require(name.isNotEmpty() && (time is Int || time is Long) && (time as Number).toLong() >= 0)
    return LovedArtist(id, name, (time as Number).toLong())
}

suspend fun DroppedNeedle.Session.suggestLovedArtists(term: String): CatalogMatches {
    val query = term.trim()
    if (query.length < 2) return CatalogMatches(emptyList(), false)
    val data = read("search/suggest", params = mapOf("q" to query, "limit" to "10"))
    val artists = data.getJSONArray("results").objects().mapNotNull { it.catalogArtist() }
        .filter { it.canLove }.distinctBy { it.id }.take(10)
    return CatalogMatches(emptyList(), data.opt("status") != "ok", artists)
}

suspend fun DroppedNeedle.Session.lovedArtists(): LovedArtists {
    val reply = read("discover/stated-artists")
    val limit = reply.get("limit") as Int
    val rows = reply.getJSONArray("items")
    val items = List(rows.length()) { rows.getJSONObject(it).lovedArtist() }
    require(limit >= 0 && items.distinctBy { it.id }.size == items.size)
    return LovedArtists(items, limit)
}

suspend fun DroppedNeedle.Session.loveArtist(artist: CatalogArtist) {
    require(artist.canLove)
    val list = lovedArtists()
    if (list[artist.id] != null || list.full) throw AnswerChanged()
    val reply = mutate("PUT", listOf("discover", "stated-artists", artist.id),
        JSONObject().put("artist_name", artist.name.trim()))
    if (reply.status != 200 || reply.json().lovedArtist().id != artist.id) throw IOException()
}

suspend fun DroppedNeedle.Session.removeLovedArtist(artist: LovedArtist) {
    if (lovedArtists()[artist.id] != artist) throw AnswerChanged()
    if (mutate("DELETE", listOf("discover", "stated-artists", artist.id)).status != 204) throw IOException()
}

class DiscoverChoice internal constructor(
    val key: String, val section: String, val title: String, val subtitle: String, val tile: String?,
    internal val loved: LovedArtist? = null, internal val answer: DiscoverAnswer? = null,
    internal val statement: List<Tuning>? = null
) {
    val editable get() = loved != null || answer?.label != null || statement?.firstOrNull()?.let {
        it.grouped || it.individual || it.source
    } == true
    val action get() = if (loved != null) "Remove" else "Undo"
    val explanation get() = when {
        loved != null -> "Remove this artist from Artists you love? Follows and downloads stay unchanged."
        statement?.firstOrNull()?.grouped == true -> "Undo this preference for all ${statement.size} artists in the group?"
        statement?.firstOrNull()?.source == true -> "Let this source influence Discover again?"
        else -> "Undo this preference on your DroppedNeedle account?"
    }
}

class DiscoverChoices internal constructor(val items: List<DiscoverChoice>, val loved: LovedArtists?, val missing: List<String>) {
    val note get() = if (missing.isEmpty()) "" else "Unavailable · " + missing.joinToString(" · ")
    fun ordered(first: String?) = items.sortedByDescending { it.key == first }
}

/** Older servers can offer feedback without stated artists. Never let an optional route hide other answers. */
suspend fun DroppedNeedle.Session.discoverChoices(artistsOnly: Boolean = false): DiscoverChoices {
    if (artistsOnly) return DiscoverChoices(emptyList(), lovedArtists(), emptyList())
    val missing = mutableListOf<String>()
    suspend fun <T> part(label: String, read: suspend () -> T): T? = try { read() }
        catch (e: CancellationException) { throw e }
        catch (e: SessionExpired) { throw e }
        catch (_: Exception) { missing.add(label); null }
    val artists = part("Artists you love") { lovedArtists() }
    val answers = part("Answers") { feedbackLedger(true).items }
    val changes = part("Tuning") { tunings() }
    if (missing.size == 3) throw IOException()
    val items = buildList {
        for (artist in artists?.items.orEmpty()) {
            add(DiscoverChoice("love:" + artist.id, "Artists you love", artist.name, "", "artist:" + artist.id, loved = artist))
        }
        for (answer in answers.orEmpty()) {
            val artist = answer.target == "artist"
            add(DiscoverChoice("answer:" + answer.target + ":" + answer.id, "Your answers", answer.title,
                listOf(if (artist) "" else answer.artist, answer.label ?: "Managed in DroppedNeedle")
                    .filter(String::isNotBlank).joinToString(" · "),
                if (artist) "artist:" + answer.id else if (answer.target == "album") "group:" + answer.id else null, answer = answer))
        }
        for (statement in changes.orEmpty().statements()) {
            val row = statement.first()
            val label = when {
                row.source -> "Excluded from Discover"
                row.grouped -> row.influence?.label + " · Group of " + statement.size
                else -> row.influence?.label ?: "Managed in DroppedNeedle"
            }
            add(DiscoverChoice("tune:" + (row.anchor ?: row.target), "Your tuning", row.groupLabel ?: row.name,
                label, if (row.grouped || row.individual) "artist:" + (row.anchor ?: row.target) else null, statement = statement))
        }
    }
    return DiscoverChoices(items, artists, missing)
}

suspend fun DroppedNeedle.Session.undoChoice(item: DiscoverChoice) {
    require(item.editable)
    when {
        item.loved != null -> removeLovedArtist(item.loved)
        item.answer != null -> undoAnswer(item.answer)
        else -> undoStatement(requireNotNull(item.statement))
    }
}
