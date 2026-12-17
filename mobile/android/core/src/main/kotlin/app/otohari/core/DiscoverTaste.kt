package app.otohari.core

import kotlin.math.roundToInt
import org.json.JSONObject
import java.io.IOException

data class PickReason(val text: String, val seeds: List<TasteArtist>)

data class TasteArtist(val id: String, val name: String, val plays: Long? = null, val imported: Long? = null) {
    val listeningSummary get() = listOfNotNull(
        plays?.let { if (it == 1L) "1 play" else "$it plays" },
        imported?.takeIf { it > 0 }?.let { "$it imported" }
    ).joinToString(" · ")
}
data class TasteGroup(val name: String, val share: Double, val artists: List<TasteArtist>,
                      internal val number: Int? = null, internal val anchor: String? = null) {
    val shareLabel get() = (share * 100).roundToInt().toString() + "% of picks"
    internal val members get() = artists.mapTo(hashSetOf()) { it.id }
    fun eligible(rows: List<Tuning>): Set<String> {
        val ids = members
        if (number == null || anchor == null || anchor !in ids ||
            rows.any { it.anchor == anchor || it.target in ids && !it.individual }) return emptySet()
        return ids - rows.map { it.target }.toSet()
    }
}
data class DiscoverTaste(val groups: List<TasteGroup>, val updating: Boolean) {
    fun ordered(first: String?): List<TasteGroup> {
        if (first == null) return groups
        val index = groups.indexOfFirst { (it.anchor ?: it.artists.firstOrNull()?.id) == first }
        return if (index <= 0) groups else listOf(groups[index]) + groups.take(index) + groups.drop(index + 1)
    }
}

enum class Influence(val code: String, val label: String) {
    More("more_from_seed", "More like this"), Less("less_from_seed", "Less like this"), Phase("phase", "It was a phase")
}

@ConsistentCopyVisibility
data class Tuning internal constructor(val target: String, val name: String, private val kind: String,
    private val timestamp: Long, private val group: String?, val groupLabel: String?) {
    val influence get() = Influence.entries.find { it.code == kind }
    internal val anchor get() = group?.lowercase()
    val grouped get() = anchor?.matches(mbid) == true && target.matches(mbid) && influence != null
    val source get() = group == null && groupLabel == null && target == "listenbrainz" && kind == "not_this_source"
    val individual get() = group == null && groupLabel == null && target.matches(mbid) && influence != null
}

internal fun JSONObject.tasteArtist(): TasteArtist? {
    val id = mbid("artist_mbid") ?: return null
    val name = (opt("name") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return TasteArtist(id, name, optLong("plays", -1).takeIf { it >= 0 }, optLong("imported_listens", -1).takeIf { it >= 0 })
}

suspend fun DroppedNeedle.Session.discoverTaste(): DiscoverTaste {
    val data = read("discover/taste")
    val groups = data.getJSONArray("groups").objects().map { group ->
        val share = group.getDouble("share")
        require(share in 0.0..1.0)
        val artists = group.getJSONArray("artists").objects().mapNotNull { it.tasteArtist() }.distinctBy { it.id }
        val number = (group.opt("group_no") as? Int)?.takeIf { it >= 0 && artists.size == group.getJSONArray("artists").length() }
        TasteGroup(group.getString("anchor_name"), share, artists, number, group.mbid("anchor_artist_mbid"))
    }
    return DiscoverTaste(groups, data.getBoolean("updating"))
}

private fun JSONObject.tuning() = Tuning(getString("target").lowercase(), getString("name"), getString("kind"),
    getLong("created_at"), if (isNull("group_anchor_mbid")) null else getString("group_anchor_mbid"),
    if (isNull("group_label")) null else getString("group_label"))

suspend fun DroppedNeedle.Session.tunings(): List<Tuning> {
    val rows = read("discover/tunings").getJSONArray("items")
    return List(rows.length()) { rows.getJSONObject(it).tuning() }
}

/** Re-read before writing. Never overwrite a web edit, group statement or unknown tuning. */
suspend fun DroppedNeedle.Session.tune(artist: TasteArtist, influence: Influence) {
    require(artist.id.matches(mbid))
    if (tunings().any { it.target == artist.id }) throw AnswerChanged()
    val reply = mutate("POST", listOf("discover", "tunings"), JSONObject().put("kind", influence.code).put("target", artist.id))
    if (reply.status != 200) throw IOException()
    val json = reply.json()
    // DN has returned both a single row and an items envelope.
    val row = if (json.has("items")) {
        val rows = json.getJSONArray("items")
        require(rows.length() == 1)
        rows.getJSONObject(0)
    } else json
    val saved = row.tuning()
    require(saved.individual && saved.target == artist.id && saved.influence == influence)
}

suspend fun DroppedNeedle.Session.undoTuning(row: Tuning) {
    require(row.individual)
    if (tunings().singleOrNull { it.target == row.target } != row) throw AnswerChanged()
    val reply = mutate("DELETE", listOf("discover", "tunings", requireNotNull(row.influence).code, row.target))
    if (reply.status != 204) throw IOException()
}

// DN stores a group instruction as one row per affected artist. Undo the exact set the listener saw.
fun List<Tuning>.statements(): List<List<Tuning>> {
    val groups = filter { it.grouped }.groupBy { it.anchor to it.influence }
    val seen = hashSetOf<Pair<String?, Influence?>>()
    return mapNotNull { row ->
        val key = row.anchor to row.influence
        when {
            !row.grouped -> listOf(row)
            seen.add(key) -> groups.getValue(key).sortedBy { it.target }
            else -> null
        }
    }
}

suspend fun DroppedNeedle.Session.tune(group: TasteGroup, influence: Influence, before: List<Tuning>) {
    val eligible = group.eligible(before)
    require(eligible.isNotEmpty())
    val snapshot = discoverTaste()
    val current = snapshot.groups.singleOrNull { it.number == group.number } ?: throw AnswerChanged()
    if (snapshot.updating || current.anchor != group.anchor || current.members != group.members ||
        current.eligible(tunings()) != eligible) throw AnswerChanged()
    val reply = mutate("POST", listOf("discover", "tunings"),
        JSONObject().put("kind", influence.code).put("group_no", group.number))
    if (reply.status != 200) throw IOException()
    val rows = reply.json().getJSONArray("items")
    val saved = List(rows.length()) { rows.getJSONObject(it).tuning() }
    require(saved.size == eligible.size && saved.map { it.target }.toSet() == eligible &&
        saved.all { it.influence == influence && it.anchor == group.anchor })
}

suspend fun DroppedNeedle.Session.undoStatement(statement: List<Tuning>) {
    val row = statement.first()
    if (row.individual && statement.size == 1) return undoTuning(row)
    require(row.grouped || row.source)
    val latest = tunings().statements().singleOrNull { group -> group.any { it.target == row.target } }
    if (latest != statement) throw AnswerChanged()
    val kind = if (row.source) "not_this_source" else requireNotNull(row.influence).code
    val reply = mutate("DELETE", listOf("discover", "tunings", kind, row.target),
        query = if (row.grouped) mapOf("group" to "true") else emptyMap())
    if (reply.status != 204) throw IOException()
}

suspend fun DroppedNeedle.Session.excludeListenBrainz() {
    if (tunings().any { it.target == "listenbrainz" }) throw AnswerChanged()
    val reply = mutate("POST", listOf("discover", "tunings"),
        JSONObject().put("kind", "not_this_source").put("target", "listenbrainz"))
    if (reply.status != 200) throw IOException()
    val json = reply.json()
    val row = if (json.has("items")) json.getJSONArray("items").objects().single() else json
    require(row.tuning().source)
}
