package app.otohari.core

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Ephemeral titles for previewing changes. Only IDs and status codes belong in the checkpoint. */
data class RequestNews(
    val arrived: List<String> = emptyList(),
    val partial: List<String> = emptyList(),
    val declined: List<String> = emptyList(),
    val approvals: Int = 0
) {
    val empty get() = arrived.isEmpty() && partial.isEmpty() && declined.isEmpty() && approvals == 0
}

internal data class RequestStamp(val asked: Long, val status: RequestStatus) {
    val watching get() = status !in setOf(RequestStatus.Imported, RequestStatus.Completed, RequestStatus.Fulfilled,
        RequestStatus.Rejected, RequestStatus.Cancelled, RequestStatus.Stopped)
}

/**
 * DN v3.5.0 history sorts on request time, not completion time. Hold the old boundary until
 * every new row and every disappearing active request has been examined. The continuation
 * includes a page of overlap to tolerate ordinary changes between two offset-based reads.
 */
@ConsistentCopyVisibility
data class RequestWatch internal constructor(
    internal val owner: String,
    internal val viewer: String,
    internal val through: Long,
    internal val marks: Map<String, RequestStamp>,
    internal val resume: Int = 1,
    internal val missing: Set<String> = emptySet(),
    internal val ceiling: Long = through,
    internal val approvals: Set<String>? = null
) {
    init {
        require(through >= 0 && ceiling >= through && resume in 1..1_000_000 && owner.isNotBlank() && viewer.length in 1..256)
        require(marks.size <= LIMIT && missing.all(marks::containsKey) && (approvals?.size ?: 0) <= LIMIT)
    }

    val trackingApprovals get() = approvals != null

    fun afterDelivery(previous: RequestWatch, personal: Boolean, reviews: Boolean): RequestWatch {
        require(owner == previous.owner && viewer == previous.viewer)
        return (if (personal) this else previous).copy(approvals = if (reviews) approvals else previous.approvals)
    }

    fun encode(): String = JSONObject().apply {
        put("version", 2)
        put("owner", owner)
        put("viewer", viewer)
        put("through", through)
        put("ceiling", ceiling)
        put("resume", resume)
        put("missing", JSONArray(missing.toList()))
        put("marks", JSONObject().apply {
            for ((id, mark) in marks) put(id, JSONArray().put(mark.asked).put(mark.status.key))
        })
        approvals?.let { put("approvals", JSONArray(it.toList())) }
    }.toString().also { require(it.length <= MAX_BYTES) }

    companion object {
        internal const val PAGES = 4
        private const val LIMIT = 8192
        private const val MAX_BYTES = 2_097_152

        fun read(raw: String?): RequestWatch? = runCatching {
            val data = JSONObject(requireNotNull(raw).also { require(it.length <= MAX_BYTES) })
            require(data.get("version") == 2)
            fun keys(field: String): Set<String> {
                val rows = data.getJSONArray(field)
                require(rows.length() <= LIMIT)
                return List(rows.length()) { (rows.get(it) as String).also { key -> require(key.length in 1..512) } }.toSet()
            }
            val marks = data.getJSONObject("marks")
            require(marks.length() <= LIMIT)
            RequestWatch(data.get("owner") as String, data.get("viewer") as String, data.getLong("through"),
                marks.keys().asSequence().associateWith { key ->
                    val entry = marks.getJSONArray(key)
                    val time = entry.getLong(0)
                    require(key.length in 1..128 && time >= 0)
                    RequestStamp(time, RequestStatus.entries.first { it.key == entry.getString(1) })
                }, data.getInt("resume"), keys("missing"), data.getLong("ceiling"), if (data.has("approvals")) keys("approvals") else null)
        }.getOrNull()
    }
}

private val RequestStatus.event get() = when (this) {
    RequestStatus.Completed, RequestStatus.Fulfilled -> RequestStatus.Imported
    RequestStatus.Partial -> RequestStatus.Incomplete
    else -> this
}

private data class AlertRow(val id: String, val stamp: RequestStamp, val title: String)

private fun JSONObject.personalRows(viewer: RequestViewer): List<AlertRow> {
    val rows = getJSONArray("items")
    return (0 until rows.length()).mapNotNull { i ->
        val row = rows.getJSONObject(i)
        // DN's member filter includes co-requesters. The owner field remains the original
        // requester. Admin history uses requester=mine, which means primary owner only.
        // Older servers can ignore this filter, so never trust another owner's admin row.
        val primary = row.opt("user_id") as? String
        if (viewer.admin && primary != viewer.id) return@mapNotNull null
        val kind = row.getString("request_kind")
        require(kind == "album" || kind == "track")
        val id = row.getString("musicbrainz_id").lowercase()
        require(id.matches(mbid))
        val time = (row.get("requested_at") as Number).toLong().also { require(it >= 0) }
        val status = RequestStatus.resolve(row.getString("status"), "", "")
        val name = (row.opt(if (kind == "track") "track_title" else "album_title") as? String).orEmpty()
        AlertRow("$kind:$id", RequestStamp(time, status), name.trim().take(180).ifEmpty { "Untitled" })
    }
}

private suspend fun DroppedNeedle.Session.personalNews(
    viewer: RequestViewer, before: RequestWatch?
): Pair<RequestWatch, RequestNews> {
    val active = read("requests/active", params = mapOf("mine_only" to "true")).personalRows(viewer)
    val marks = before?.marks.orEmpty().toMutableMap()
    val open = active.mapTo(mutableSetOf()) { it.id }
    val missing = if (before != null && before.resume > 1) before.missing.toMutableSet()
        else marks.filterValues { it.watching }.keys.toMutableSet()
    missing.removeAll(open)
    for (row in active) marks[row.id] = row.stamp
    val arrived = mutableListOf<String>()
    val partial = mutableListOf<String>()
    val declined = mutableListOf<String>()
    val through = before?.through ?: 0L
    var newest = before?.ceiling ?: 0L
    var page = before?.resume ?: 1
    var finished = false
    for (attempt in 1..RequestWatch.PAGES) {
        val reply = read("requests/history", params = buildMap {
            put("page", page.toString())
            put("page_size", "100")
            if (viewer.admin) put("requester", "mine")
        })
        val pages = reply.getInt("total_pages")
        require(reply.getInt("page") == page && pages >= 1)
        val rows = reply.personalRows(viewer)
        require(rows.size <= 100)
        for (row in rows) {
            if (page == 1) newest = maxOf(newest, row.stamp.asked)
            missing.remove(row.id)
            if (row.id in open) continue
            val old = marks[row.id]
            if (old == null && row.stamp.asked < through && row.stamp.status != RequestStatus.Failed) continue
            if (old != null && row.stamp.asked < old.asked) continue
            marks[row.id] = row.stamp
            if (before == null || old == row.stamp || old != null && old.asked == row.stamp.asked && old.status.event == row.stamp.status.event) continue
            when (row.stamp.status.event) {
                RequestStatus.Imported -> arrived += row.title
                RequestStatus.Incomplete -> partial += row.title
                RequestStatus.Rejected -> declined += row.title
                else -> Unit // A failed request may be retried with the same ID and timestamp.
            }
        }
        val floor = if (before == null) newest else through
        val passed = rows.any { it.stamp.asked < floor }
        if (page >= pages || (passed && missing.isEmpty())) {
            finished = true
            break
        }
        page++
    }
    // Never switch on halfway through the initial timestamp cohort. A retry is safer
    // than presenting old entries on the next poll as new completions.
    if (before == null && !finished) throw IOException("Baseline incomplete")
    if (finished) {
        marks.keys.removeAll(missing)
        marks.entries.removeAll { (_, stamp) -> !stamp.watching && stamp.asked < newest }
    }
    val watch = RequestWatch(offlineScope, viewer.id, if (finished) newest else through, marks,
        if (finished) 1 else page - 1, if (finished) emptySet() else missing, newest)
    return watch to RequestNews(arrived, partial, declined)
}

private suspend fun DroppedNeedle.Session.approvalIDs(viewer: RequestViewer): Set<String> {
    val singles = read("requests/approvals").getJSONArray("items")
    val batches = playlistApprovals(viewer)
    val grouped = batches.filter { it.libraryUser == null }
        .flatMap { card -> card.items.map { (if (card.tracks) "track:" else "album:") + it.id.lowercase() } }.toSet()
    return buildSet {
        for (i in 0 until singles.length()) {
            val row = singles.getJSONObject(i)
            val kind = row.getString("request_kind")
            val id = row.getString("musicbrainz_id").lowercase()
            require((kind == "album" || kind == "track") && id.matches(mbid))
            if ("$kind:$id" !in grouped) add("$kind:$id:" + row.getLong("requested_at"))
        }
        for (card in batches) {
            if (card.libraryUser == null) add("card:" + card.id.lowercase())
            else for (item in card.items) add("add:${card.libraryUser}:${item.id}:${item.askedAt}")
        }
    }.also { keys -> require(keys.all { it.length <= 512 }) }
}

private suspend fun <T> attemptLane(block: suspend () -> T): T? = try { block() }
catch (e: CancellationException) { throw e }
catch (e: SessionExpired) { throw e }
catch (_: Exception) { null }

/** A confirmed account change retires this watch. A failed profile read is retryable. */
class RequestAlertAccountChanged internal constructor() : IOException()

/** Never merge listeners. A role change starts a fresh approvals baseline. */
suspend fun DroppedNeedle.Session.requestNews(before: RequestWatch?): Pair<RequestWatch, RequestNews> {
    if (!mayCheckRequests) throw IOException()
    if (before != null && before.owner != offlineScope) throw RequestAlertAccountChanged()
    val viewer = requestViewer(withVersion = false) ?: throw IOException()
    if (before != null && before.viewer != viewer.id) throw RequestAlertAccountChanged()
    val personal = attemptLane { personalNews(viewer, before) }
    if (personal == null && (before == null || !viewer.admin)) throw IOException()
    val approvals = if (viewer.admin) attemptLane { approvalIDs(viewer) } else null
    if (personal == null && approvals == null) throw IOException()
    // History is scoped differently for admins and members. If the listener was
    // promoted while paging, a foreign row need not be a co-request. Retry the
    // whole poll under stable permissions before storing or delivering either lane.
    if (!mayCheckRequests) throw IOException()
    val current = requestViewer(withVersion = false) ?: throw IOException()
    if (current.id != viewer.id) throw RequestAlertAccountChanged()
    if (current.admin != viewer.admin || !mayCheckRequests) throw IOException()
    val state = personal?.first ?: requireNotNull(before)
    val new = if (approvals != null && before?.approvals != null) (approvals - before.approvals).size else 0
    return state.copy(approvals = if (viewer.admin) approvals ?: before?.approvals else null) to
        (personal?.second ?: RequestNews()).copy(approvals = new)
}
