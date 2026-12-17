package app.otohari.core

import org.json.JSONObject
import kotlin.math.ceil

private val objections = mapOf(
    "quality_outside_range" to "Quality outside your configured range",
    "over_size_cap" to "Exceeds your size limit",
    "ignored_term" to "Contains an ignored term",
    "required_term_missing" to "Missing a required term",
    "below_minimum_score" to "Below your minimum score"
)

@ConsistentCopyVisibility
data class ReleaseMatch internal constructor(
    val index: Int, val title: String, val tier: String, val source: String, val summary: String,
    val note: String, val files: List<String>, private val refused: List<String>, private val identity: String
) {
    val warnings get() = refused.map { objections[it] ?: "Unknown download restriction" }
    val canPick get() = refused.all { it in objections } && when (tier) {
        "recommended", "possible" -> refused.isEmpty()
        "refused" -> refused.isNotEmpty()
        else -> false
    }
    val label get() = when (tier) {
        "recommended" -> "Recommended match"
        "possible" -> "Possible match"
        "refused" -> "Outside download settings"
        else -> "Unsupported match"
    }
}

enum class SearchEnd(val label: String, val effect: String, internal val path: String) {
    Watch("Keep watching", "Pass on these matches and add the album to the wanted watchlist?", "dismiss"),
    Stop("Stop search", "Close the search and cancel the waiting download?", "cancel")
}

@ConsistentCopyVisibility
data class ReleaseReview internal constructor(
    internal val origin: ReviewOrigin, internal val jobId: String, private val edition: String,
    val status: String, val reason: String, val matches: List<ReleaseMatch>, private val linked: Boolean
) {
    val choices get() = buildList {
        if (status == "completed" && linked) add(SearchEnd.Watch)
        if (status in setOf("searching", "completed", "failed")) add(SearchEnd.Stop)
    }
}

private fun JSONObject.field(key: String) = opt(key) as? String ?: ""
private fun JSONObject.releaseMatch(): ReleaseMatch {
    val index = getInt("candidate_index")
    require(index >= 0 && getString("title").isNotBlank())
    val files = getJSONArray("files")
    val names = List(files.length()) { n ->
        val file = files.getJSONObject(n)
        val name = file.getString("filename").substringAfterLast('/').substringAfterLast('\\')
        file.optInt("bitrate").takeIf { it > 0 }?.let { "$name · $it kbps" } ?: name
    }
    val refused = if (has("refusal")) getJSONArray("refusal").let { reasons ->
        List(reasons.length()) { reasons.getString(it) }
    } else emptyList()
    val source = listOf(field("source").removePrefix("plugin:"), field("username").ifEmpty { field("indexer") })
        .filter(String::isNotEmpty).joinToString(" · ")
    val bytes = getLong("size_bytes")
    val summary = listOfNotNull(field("format").takeIf(String::isNotEmpty),
        if (optInt("tracks_total") > 0 && !isNull("tracks_matched"))
            "${getInt("tracks_matched")} of ${getInt("tracks_total")} tracks"
        else optInt("file_count").takeIf { it > 0 }?.let { if (it == 1) "1 file" else "$it files" },
        if (bytes > 0) ceil(bytes / 1048576.0).toLong().toString() + " MiB" else null)
    // Preserve full paths and exact byte counts for conflict detection. Show only file names.
    val identity = listOf(field("source"), field("username"), field("indexer"), bytes, files).joinToString("\u0000")
    return ReleaseMatch(index, getString("title"), getString("tier"), source, summary.joinToString(" · "),
        optJSONObject("note")?.field("text").orEmpty(), names, refused, identity)
}

internal sealed interface ReviewOrigin {
    data class Request(val handle: RequestHandle) : ReviewOrigin
    data class Download(val review: TransferReview) : ReviewOrigin
}

suspend fun DroppedNeedle.Session.releaseReview(handle: RequestHandle): ReleaseReview {
    require(handle.canReview)
    val group = requireNotNull(handle.group)
    val task = findTransfer(group, handle.task)
    val job = task.field("search_job_id")
    if (task.mbid("release_group_mbid") != group || task.field("user_id").isBlank() ||
        !handle.viewer.mayReview(task.getString("user_id")) ||
        task.field("status") != "queued" || !task.isNull("candidate_index") || task.opt("held_for_review") != false ||
        !job.matches(Regex("[A-Za-z0-9_-]{1,256}"))) throw RequestChanged()
    return fetchReview(ReviewOrigin.Request(handle), job, group)
}

suspend fun DroppedNeedle.Session.releaseReview(review: TransferReview): ReleaseReview {
    checkTransfer(review)
    return fetchReview(ReviewOrigin.Download(review), review.job, review.ticket.group)
}

private suspend fun DroppedNeedle.Session.fetchReview(origin: ReviewOrigin, id: String, expectedGroup: String): ReleaseReview {
    val job = read("downloads/search", id)
    val group = job.mbid("release_group_mbid")
    if (job.getString("job_id") != id || (!job.isNull("release_group_mbid") && group != expectedGroup)) throw RequestChanged()
    val reason = job.optJSONObject("reason")
    val detail = listOfNotNull(reason?.field("text"), reason?.field("action")).joinToString(" ").trim()
    val status = job.getString("status")
    // A completed manual search must match the edition choice we sent, even if DN reused a job.
    if (status == "completed" && origin is ReviewOrigin.Download && origin.review.search != null) {
        val ticket = origin.review.ticket
        if (ticket.editionPinned != null) {
            val pinned = ticket.editionPinned && origin.review.search != TransferAction.SearchAny
            if (group != expectedGroup || job.opt("edition_pinned") != pinned ||
                pinned && job.mbid("release_mbid") != ticket.edition) throw RequestChanged()
        }
    }
    val items = job.getJSONArray("candidates")
    val matches = if (status == "completed") List(items.length()) { items.getJSONObject(it).releaseMatch() } else emptyList()
    if (matches.distinctBy { it.index }.size != matches.size) throw RequestChanged()
    return ReleaseReview(origin, id, job.field("release_mbid"), status, detail, matches, group != null)
}

private suspend fun DroppedNeedle.Session.checkReview(review: ReleaseReview) {
    val current = when (val origin = review.origin) {
        is ReviewOrigin.Request -> { checkRequest(origin.handle); releaseReview(origin.handle) }
        is ReviewOrigin.Download -> releaseReview(origin.review)
    }
    if (current != review) throw RequestChanged()
}

suspend fun DroppedNeedle.Session.selectRelease(review: ReleaseReview, match: ReleaseMatch, overrideSettings: Boolean) {
    require(match in review.matches && match.canPick && overrideSettings == match.warnings.isNotEmpty())
    checkReview(review)
    val reply = mutate("POST", listOf("downloads", "search", review.jobId, "pick"),
        JSONObject().put("candidate_index", match.index).put("confirm_policy_break", overrideSettings))
    if (reply.status != 200 || reply.json().field("task_id").isBlank()) throw RequestChanged()
}

suspend fun DroppedNeedle.Session.endSearch(review: ReleaseReview, choice: SearchEnd) {
    require(choice in review.choices)
    checkReview(review)
    val reply = mutate("POST", listOf("downloads", "search", review.jobId, choice.path), JSONObject())
    if (reply.status != 200 || reply.json().opt("success") != true) throw RequestChanged()
}
