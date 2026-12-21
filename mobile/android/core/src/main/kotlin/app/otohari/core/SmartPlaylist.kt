package app.otohari.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.coroutineContext

private const val endpoint = "smart-playlists"
class SmartLimit : IOException()
@ConsistentCopyVisibility
data class AccountList internal constructor(
    val id: String, val title: String, val minimum: Int, val editable: Boolean,
    val revision: Long?, val definition: AccountRules?, val artistNames: Map<String, String>
) {
    // Legacy minimums are 1–5. An unknown group is still evidence of DN support.
    val usesRuleGroup get() = minimum == 0
    val pin get() = Pin(Kind.Smart, id, title, when {
        !editable -> "DN · View only"
        definition == null -> "DN · $minimum ★ and up"
        else -> "DN · " + definition.matchLabel + " · " +
            (definition.rules.map { it.label(artistNames) } + definition.groups.map { it.label(artistNames) }).joinToString(" · ")
    })
    internal val condition get() = revision?.let { mapOf("expected_revision" to it.toString()) }.orEmpty()
}

private fun JSONObject.definition(): AccountList {
    val title = get("name") as String
    require(title.isNotBlank())
    val modern = has("rule_group")
    val minimum = if (modern) 0 else get("min_rating") as Int
    require(modern || minimum in 1..5)
    val revision = when (val n = opt("revision")) {
        is Long -> n
        is Int -> n.toLong()
        else -> null
    }?.takeIf { it > 0 }
    val definition = if (modern) runCatching { AccountRules.parse(this) }.getOrNull() else null
    val names = optJSONObject("artist_names")
    val known = setOf("name", "id", "cover_urls", "track_count", "revision") +
        if (modern) setOf("rule_group", "artist_names", "sort", "order", "limit") else setOf("min_rating")
    val editable = keys().asSequence().all { it in known } &&
        (!modern || definition != null) && (revision != null || !modern && !has("revision"))
    return AccountList(identifier(get("id") as String), title, minimum, editable, revision, definition,
        names?.keys()?.asSequence()?.associateWith { names.optString(it) }.orEmpty())
}

// When there are no summaries, distinguish a rule-aware endpoint from older DN
// silently ignoring unknown query parameters. Only accept DN's specific validation.
suspend fun DroppedNeedle.Session.supportsRuleGroups(): Boolean {
    val reply = mutate("GET", listOf("library", "tracks"), query = mapOf(
        "rule_group" to """{"match":"all","rules":[]}""", "limit" to "1"))
    if (reply.status == 408 || reply.status == 429 || reply.status in 500..599) throw IOException()
    return reply.status == 400 && reply.json().optJSONObject("error")?.optString("message") ==
        "rule_group must include at least 1 rule"
}

suspend fun DroppedNeedle.Session.previewAccount(rules: AccountRules): List<Track> {
    val count = minOf(10, rules.limit ?: 10)
    val previewSort = when (rules.playlistOrder) {
        null -> rules.sort.key
        PlaylistOrder.Random -> PlaylistOrder.Random.key
        else -> TrackSort.Title.key
    }
    val rows = read("library/tracks", params = mapOf("limit" to count.toString(), "rule_group" to rules.query(),
        "sort" to previewSort, "order" to rules.order)).getJSONArray("items")
    require(rows.length() <= count)
    return rows.objects().map { it.libraryTrack() }
}

// An older server should still allow device-only rules.
suspend fun DroppedNeedle.Session.accountLists(): List<AccountList>? =
    smartSummaries()?.map { it.first }

internal suspend fun DroppedNeedle.Session.smartSummaries(): List<Pair<AccountList, CollectionArt>>? {
    val reply = mutate("GET", listOf(endpoint))
    if (reply.status in listOf(404, 405, 501)) return null
    if (reply.status != 200) throw IOException()
    val items = JSONArray(reply.bytes.decodeToString()).objects().mapNotNull { row ->
        val list = runCatching { row.definition() }.getOrNull() ?: return@mapNotNull null
        // A smart ID must never resolve a regular playlist's custom cover.
        list to CollectionArt.playlist(row, "")
    }
    require(items.distinctBy { it.first.id }.size == items.size)
    return items
}

private suspend fun DroppedNeedle.Session.recheck(original: AccountList): AccountList {
    if (!original.editable) throw PlaylistChanged()
    val reply = mutate("GET", listOf(endpoint, original.id))
    if (reply.status != 200) throw PlaylistChanged()
    val current = runCatching { reply.json().definition() }.getOrElse { throw PlaylistChanged() }
    if (current.id != original.id || !current.editable || current.revision != original.revision ||
        (current.definition == null) != (original.definition == null)) throw PlaylistChanged()
    return current
}

suspend fun DroppedNeedle.Session.saveAccountList(name: String, minimum: Int, original: AccountList? = null): AccountList {
    var title = name.trim()
    var rating = minimum
    require(title.isNotBlank() && title.none(Char::isISOControl) && title.toByteArray().size <= 200 && minimum in 1..5)
    if (original != null) {
        if (original.minimum == 0) throw PlaylistChanged()
        val latest = recheck(original)
        fun <T> merge(old: T, current: T, wanted: T): T = when {
            wanted == old -> current
            current == old || current == wanted -> wanted
            else -> throw PlaylistChanged()
        }
        title = merge(original.title, latest.title, title)
        rating = merge(original.minimum, latest.minimum, rating)
        if (title == latest.title && rating == latest.minimum) return latest
    }
    val body = JSONObject().put("name", title).put("min_rating", rating)
    return writeDefinition(body, original)
}

suspend fun DroppedNeedle.Session.saveAccountList(name: String, rules: AccountRules, original: AccountList? = null,
                                                 createKey: java.util.UUID): AccountList {
    val title = name.trim()
    require(title.isNotBlank() && title.none(Char::isISOControl) && title.toByteArray().size <= 200)
    if (original != null && (!original.editable || original.definition == null || original.revision == null))
        throw PlaylistChanged()
    val body = JSONObject().put("name", title).put("rule_group", rules.group())
        .put("sort", rules.sortKey).put("order", rules.order).put("limit", rules.limit ?: JSONObject.NULL)
    if (original == null) body.put("idempotency_key", createKey.toString())
    return writeDefinition(body, original).also { require(it.revision != null && it.definition != null) }
}

private suspend fun DroppedNeedle.Session.writeDefinition(body: JSONObject, original: AccountList?): AccountList {
    val reply = if (original == null) mutate("POST", listOf(endpoint), body)
        else mutate("PUT", listOf(endpoint, original.id), body, original.condition)
    if (reply.status in listOf(404, 409, 412)) throw PlaylistChanged()
    if (reply.status !in 200..201) throw IOException()
    return reply.json().definition().also { require(original == null || original.id == it.id) }
}

suspend fun DroppedNeedle.Session.deleteAccountList(original: AccountList) {
    if (!original.editable || original.revision == null && recheck(original) != original) throw PlaylistChanged()
    when (mutate("DELETE", listOf(endpoint, original.id), query = original.condition).status) {
        204 -> Unit
        404, 409, 412 -> throw PlaylistChanged()
        else -> throw IOException()
    }
}

internal fun JSONObject.libraryTrack() =
    Track(identifier(getString("id")), getString("title"), getString("artist_name"),
        getString("album_title"), identifier(getString("album_id")), duration(), loudness(true), seed(),
        optInt("track_number").takeIf { it > 0 }, optInt("disc_number").takeIf { it > 0 },
        optionalID("artist_id"), dateAdded(), optionalID("album_artist_id"), albumArtistName(),
        releaseYear(), sourceFormat(), sourceAudio = sourceAudio())

// The driver checks uniqueness across pages. A secondary stream only needs its
// current page of IDs, since the driver will visit each matching ID exactly once.
private class SmartCursor(private val session: DroppedNeedle.Session, private val plan: SmartPlan,
                          private val automatic: Boolean, private val view: AlbumView, private val id: String? = null) {
    private val path = if (id == null) listOf("library", "tracks") else listOf(endpoint, id, "tracks")
    private val cursors = hashSetOf<String>()
    private var total: Int? = null
    private var count = 0
    private var cursor: String? = null
    var ended = false
        private set
    private val pending = ArrayDeque<String>()

    suspend fun page(): Pair<JSONArray, JSONObject?>? {
        coroutineContext.ensureActive()
        if (ended) return null
        val params = plan.params.toMutableMap()
        if (view != AlbumView.Mine) params["view"] = view.wire
        params["limit"] = "200"
        cursor?.let { params[if (id == null) "after" else "cursor"] = it }
        val reply = session.mutate("GET", path, query = params)
        if (reply.status != 200) throw IOException()
        val page = reply.json()
        val items = page.getJSONArray("items")
        require(items.length() <= 200)
        val stats = if (plan.history) page.getJSONObject("play_stats") else null
        val key = if (id == null) "next" else "next_cursor"
        val next = if (page.isNull(key)) null else page.get(key) as String
        count += items.length()
        if (automatic) {
            require(page.has("total") && (id == null || page.has(key)))
            val size = if (id != null && page.isNull("total")) null else page.get("total") as Int
            require(total == null || size == total)
            total = size
            if (size != null) require(if (next == null) size == count else size > count)
        }
        if (next != null && (items.length() == 0 || next.length !in 1..8192 || !cursors.add(next)))
            throw PlaylistChanged()
        cursor = next
        ended = next == null
        return items to stats
    }

    suspend fun peek(): String? {
        if (pending.isEmpty()) {
            val rows = page()?.first ?: return null
            repeat(rows.length()) { pending.add(identifier(rows.getJSONObject(it).getString("id"))) }
        }
        return pending.firstOrNull()
    }

    suspend fun consume(track: String): Boolean {
        if (peek() != track) return false
        pending.removeFirst()
        return true
    }
}

suspend fun DroppedNeedle.Session.previewSmart(rules: SmartRules): List<Track> {
    require(rules.valid)
    return resolveSmart(rules = rules.copy(limit = minOf(10, rules.limit ?: 10)))
}

// Resolve the complete snapshot before replacing playback. A failed page must never become a short queue.
internal suspend fun DroppedNeedle.Session.resolveSmart(id: String? = null, rules: SmartRules? = null,
    now: Double = System.currentTimeMillis() / 1000.0, automatic: Boolean = false,
    takeFirst: Int? = null, preview: (suspend (Int, List<Track>) -> Unit)? = null): List<Track> =
    smartResults(id, rules, now, automatic, takeFirst, preview).tracks

// Every stream in an ordered merge must see the same collection. Only the
// matching driver rows decide which albums need approval, after all predicates.
internal suspend fun DroppedNeedle.Session.smartResults(id: String? = null, rules: SmartRules? = null,
    now: Double = System.currentTimeMillis() / 1000.0, automatic: Boolean = false,
    takeFirst: Int? = null, preview: (suspend (Int, List<Track>) -> Unit)? = null,
    view: AlbumView = AlbumView.Mine): TrackPage = withContext(Dispatchers.Default) {
    require((id == null) != (rules == null))
    val access = if (view == AlbumView.Mine) null else requireNotNull(libraryAccess).also {
        require(view in it.views() && id == null && !automatic && preview == null && takeFirst == null && rules?.limit == null)
    }
    val approvals = linkedMapOf<String, Pick>()
    val merge = rules?.takeIf { it.orderedMerge }?.let(::SmartMerge)
    val others = merge?.others?.mapValues { SmartCursor(this@smartResults, it.value, automatic, view) }.orEmpty()
    val plans = merge?.let { listOf(it.main) } ?: rules?.plans() ?: listOf(SmartPlan())
    val union = linkedMapOf<String, Track>()
    for (plan in plans) {
        val stream = SmartCursor(this@smartResults, plan, automatic, view, id)
        val seen = hashSetOf<String>()
        while (true) {
            val (items, stats) = stream.page() ?: break
            repeat(items.length()) {
                val row = items.getJSONObject(it)
                val track = row.libraryTrack()
                if (!seen.add(track.id)) throw PlaylistChanged()
                if (merge != null) {
                    for ((index, other) in others) merge.flags[index] = other.consume(track.id)
                }
                if (merge?.matches(row, stats, now) ?: plan.matches(row, stats, now)) {
                    if (access == null || access.direct(row.place())) union.putIfAbsent(track.id, track)
                    else approvals.getOrPut(track.albumId) {
                        Pick(Pin(Kind.Album, track.albumId, track.album, row.libraryDetail(track.artist)), "Albums")
                    }
                }
                if (union.size + approvals.size > 10_000) throw SmartLimit()
                if (union.size == rules?.limit || union.size == takeFirst) return@withContext TrackPage(union.values.toList(), null)
            }
            // Preview only. Never expose a partial snapshot as a playable or saved playlist.
            if (preview != null && !stream.ended && union.isNotEmpty()) {
                preview(union.size, union.values.take(40))
            }
        }
    }
    for (other in others.values) if (other.peek() != null) throw PlaylistChanged()
    if (access != null && libraryAccess != access) throw PlaylistChanged()
    TrackPage(union.values.toList(), null).also { it.approvalAlbums = approvals.values.toList() }
}
