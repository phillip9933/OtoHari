package app.otohari.core

import org.json.JSONObject

// Terminal and approval rows can still carry details from an earlier task.
enum class RequestStatus(val key: String, val label: String, val tone: StatusTone? = null) {
    Pending("pending", "Pending"),
    Queued("queued", "Queued"),
    Downloading("downloading", "Downloading", StatusTone.Info),
    AwaitingReview("awaiting_review", "Waiting for release selection", StatusTone.Warning),
    AwaitingApproval("awaiting_approval", "Awaiting approval", StatusTone.Warning),
    Importing("importing", "Importing", StatusTone.Info),
    Searching("searching", "Searching"),
    Cancelling("cancelling", "Cancelling"),
    Cancelled("cancelled", "Cancelled"),
    Failed("failed", "Failed", StatusTone.Error),
    Imported("imported", "Imported", StatusTone.Success),
    Incomplete("incomplete", "Incomplete", StatusTone.Warning),
    Rejected("rejected", "Declined", StatusTone.Error),
    NoDownloadSource("no_download_source", "Waiting for a download source", StatusTone.Warning),
    RequestQuotaFull("request_quota_full", "Waiting for request quota", StatusTone.Warning),
    StorageFull("storage_full", "Waiting for storage space", StatusTone.Warning),
    WaitingToStart("waiting_to_start", "Waiting to start"),
    Scheduled("scheduled_for_release", "Scheduled"),
    SettingsUnreadable("settings_unreadable", "Waiting for server settings", StatusTone.Warning),
    Completed("completed", "Completed", StatusTone.Success),
    Fulfilled("fulfilled", "Fulfilled", StatusTone.Success),
    Partial("partial", "Partial", StatusTone.Warning),
    Processing("processing", "Processing", StatusTone.Info),
    HeldForReview("held_for_review", "Held for review", StatusTone.Warning),
    Watching("watching", "Watching", StatusTone.Info),
    Retrying("retrying", "Retrying", StatusTone.Warning),
    Stopped("stopped", "Stopped"),
    Unknown("unknown", "Status unavailable");

    companion object {
        private val states = entries.associateBy { it.key }

        internal fun resolve(state: String, task: String, waiting: String): RequestStatus {
            val row = states[state] ?: Unknown
            if (row != Pending && row != Queued && row != Downloading) return row
            when (val live = states[task] ?: Unknown) {
                AwaitingReview, Importing, Searching, Downloading, Queued,
                Processing, HeldForReview, Watching, Retrying -> return live
                else -> Unit
            }
            return when (val reason = states[waiting] ?: Unknown) {
                NoDownloadSource, RequestQuotaFull, StorageFull, WaitingToStart, Scheduled, SettingsUnreadable -> reason
                else -> row
            }
        }
    }
}

data class RequestEntry(val title: String, val detail: String, val state: RequestStatus, val progress: Int?,
                        val request: RequestHandle? = null, val requester: String = "",
                        val media: RequestMedia? = null) {
    val status get() = state.label
}
data class RequestMedia(val kind: CatalogKind, val title: String, val artist: String, val group: String?,
                        val timestamp: Long?, val completed: Boolean) {
    fun sample() = if (title.isNotBlank() && artist.isNotBlank()) CatalogItem(kind, title, artist, "", true) else null
}
enum class RequestHistoryStatus(val label: String, val key: String) {
    Any("All statuses", ""), Imported("Imported", "imported"), Incomplete("Incomplete", "incomplete"),
    Failed("Failed", "failed"), Cancelled("Cancelled", "cancelled"), Rejected("Rejected", "rejected"),
    Reimportable("Can reimport", "reimportable")
}
enum class RequestHistoryOrder(val label: String, val key: String) {
    Newest("Newest first", ""), Oldest("Oldest first", "oldest"), Status("By status", "status")
}
enum class HistoryOwner(val label: String, val key: String) {
    All("Everyone", ""), Mine("My requests", "mine"), Others("Other listeners", "others")
}
data class RequestHistoryFilter(val status: RequestHistoryStatus = RequestHistoryStatus.Any, val order: RequestHistoryOrder = RequestHistoryOrder.Newest,
                                val owner: HistoryOwner = HistoryOwner.All)

data class RequestActivity(val items: List<RequestEntry>, val page: Int, val pages: Int, val admin: Boolean, val total: Int? = null)

private fun JSONObject.entry(viewer: RequestViewer?, lane: RequestLane, page: Int, filter: RequestHistoryFilter): RequestEntry {
    fun text(key: String) = (opt(key) as? String)?.trim().orEmpty()
    val album = text("album_title")
    val track = text("track_title").takeIf { text("request_kind") == "track" }.orEmpty()
    val scheduled = if (text("request_kind") == "album" && text("status") in listOf("queued", "awaiting_approval") &&
        text("task_id").isEmpty() && text("task_state").isEmpty()) releaseDate(text("scheduled_for")) else null
    val waiting = text("waiting_reason").ifEmpty { if (scheduled != null) RequestStatus.Scheduled.key else "" }
    val state = RequestStatus.resolve(text("status"), text("task_state"), waiting)
    val detail = listOf(scheduled?.let { "Release $it" }.orEmpty(), text("artist_name"), if (track.isNotEmpty()) album else "", text("quality"))
        .filter(String::isNotEmpty).joinToString(" · ")
    val progress = (opt("progress") as? Number)?.toDouble()?.takeIf {
        state == RequestStatus.Downloading && it in 0.0..100.0
    }?.toInt()
    fun timestamp(key: String) = (opt(key) as? Number)?.toLong()?.takeIf { it in 1L..253402300799L }
    val completed = timestamp("completed_at")
    val time = completed ?: timestamp("requested_at")
    val media = when (text("request_kind")) {
        "track" -> RequestMedia(CatalogKind.Track, track, text("artist_name"), mbid("track_release_group_mbid"), time, completed != null)
        "album" -> RequestMedia(CatalogKind.Album, album, text("artist_name"), mbid("musicbrainz_id"), time, completed != null)
        else -> null
    }
    return RequestEntry(track.ifEmpty { album }.ifEmpty { "Untitled" }, detail, state, progress,
        viewer?.let { handle(it, lane, page, filter, scheduled?.takeIf { state == RequestStatus.Scheduled }) }, if (viewer?.admin == true) text("requested_by_name") else "", media)
}

enum class RequestLane(val label: String) {
    Mine("My active"), History("History"), All("All active"), Approvals("Approvals")
}

enum class RequestAction(val label: String, val effect: String) {
    Withdraw("Withdraw", "Remove your request. Other listeners keep theirs."),
    Cancel("Cancel request", "Ask DroppedNeedle to stop this request for all listeners."),
    SearchNow("Search now", "Start searching before release day. This counts toward request quota."),
    Retry("Retry", "Submit this request again under the server’s approval rules."),
    Approve("Approve", "Allow DroppedNeedle to start this request."),
    Reject("Decline", "Decline this request for its listeners.")
}

class RequestChanged : java.io.IOException()

internal data class RequestViewer(val id: String, val admin: Boolean, val reviewOthers: Boolean) {
    fun mayReview(owner: String) = id == owner || reviewOthers
}

@ConsistentCopyVisibility
data class RequestHandle internal constructor(
    internal val viewer: RequestViewer, internal val lane: RequestLane, internal val page: Int,
    internal val id: String, internal val kind: String, internal val group: String?, internal val owner: String,
    internal val task: String, private val state: String, private val taskState: String,
    private val requestedAt: Long, private val others: Int, private val edition: String?, internal val filter: RequestHistoryFilter,
    private val scheduledFor: String? = null
) {
    private val active get() = lane == RequestLane.Mine || lane == RequestLane.All
    val canReview get() = active && viewer.mayReview(owner) && group != null && task.isNotBlank() &&
        state in setOf("queued", "pending", "downloading", "awaiting_review") && taskState == "awaiting_review"
    val actions get() = when {
        lane == RequestLane.Approvals && viewer.admin && state == "awaiting_approval" ->
            listOf(RequestAction.Approve, RequestAction.Reject)
        active && kind == "album" && (viewer.admin || viewer.id == owner) && state == "queued" &&
            scheduledFor != null && releaseDate(scheduledFor, future = true) != null ->
            listOf(RequestAction.SearchNow, RequestAction.Cancel)
        active && state in setOf("pending", "queued", "downloading", "awaiting_approval") && taskState != "importing" ->
            listOf(if (!viewer.admin && viewer.id != owner) RequestAction.Withdraw else RequestAction.Cancel)
        lane == RequestLane.History && state in setOf("failed", "cancelled", "incomplete") ->
            listOf(RequestAction.Retry)
        else -> emptyList()
    }
}

private fun JSONObject.handle(viewer: RequestViewer, lane: RequestLane, page: Int, filter: RequestHistoryFilter,
                              scheduledFor: String?): RequestHandle? {
    val id = mbid("musicbrainz_id") ?: return null
    val kind = optString("request_kind").takeIf { it == "album" || it == "track" } ?: return null
    val owner = (opt("user_id") as? String)?.takeIf(String::isNotBlank) ?: return null
    val date = opt("requested_at") as? Number ?: return null
    val state = optString("status")
    return RequestHandle(viewer, lane, page, id, kind, if (kind == "album") id else mbid("track_release_group_mbid"),
        owner, opt("task_id") as? String ?: "", state, opt("task_state") as? String ?: state,
        date.toLong(), optInt("requester_count"), mbid("release_mbid"), filter, scheduledFor)
}

private suspend fun DroppedNeedle.Session.optionalRequestField(path: String): JSONObject? = try {
    read(path)
} catch (e: kotlinx.coroutines.CancellationException) { throw e }
catch (e: SessionExpired) { throw e }
catch (_: Exception) { null }

internal suspend fun DroppedNeedle.Session.requestViewer(withVersion: Boolean = true): RequestViewer? {
    val profile = optionalRequestField("me") ?: return null
    val id = (profile.opt("id") as? String)?.takeIf(String::isNotBlank) ?: return null
    val role = profile.optString("role")
    if (role !in setOf("admin", "trusted", "user")) return null
    val admin = role == "admin"
    // Reviewing another listener's search requires stable DN 3.4 or newer.
    val version = if (admin && withVersion) optionalRequestField("version")?.optString("version") else null
    val parts = Regex("""v?(\d+)\.(\d+)\.\d+(?:\+[\w.-]+)?""").matchEntire(version.orEmpty())?.groupValues
    val major = parts?.get(1)?.toIntOrNull() ?: 0
    val minor = parts?.get(2)?.toIntOrNull() ?: 0
    return RequestViewer(id, admin, admin && (major > 3 || (major == 3 && minor >= 4)))
}

suspend fun DroppedNeedle.Session.requestActivity(lane: RequestLane, page: Int = 1,
                                                   filter: RequestHistoryFilter = RequestHistoryFilter()): RequestActivity {
    require(lane == RequestLane.History || filter == RequestHistoryFilter())
    require(page >= 1 && (lane == RequestLane.History || page == 1))
    val viewer = requestViewer()
    if (lane == RequestLane.All || lane == RequestLane.Approvals) require(viewer?.admin == true)
    require(filter.status != RequestHistoryStatus.Reimportable || viewer?.admin == true)
    val result = when (lane) {
        RequestLane.History -> read("requests/history", params = buildMap {
            put("page", page.toString())
            put("page_size", "30")
            if (filter.owner != HistoryOwner.All) {
                require(viewer?.admin == true && libraryAccess?.admin == true)
                put("requester", filter.owner.key)
            }
            if (filter.status != RequestHistoryStatus.Any) put("status", filter.status.key)
            if (filter.order != RequestHistoryOrder.Newest) put("sort", filter.order.key)
        })
        RequestLane.Mine -> read("requests/active", params = mapOf("mine_only" to "true"))
        RequestLane.All -> read("requests/active")
        RequestLane.Approvals -> read("requests/approvals")
    }
    val items = result.getJSONArray("items")
    val pages = if (lane == RequestLane.History) result.getInt("total_pages") else 1
    require(lane != RequestLane.History || (result.getInt("page") == page && pages >= page))
    // Older servers may ignore mine_only for administrators. Keep other users in All active.
    val rows = List(items.length()) { items.getJSONObject(it) }
        .filter { lane != RequestLane.Mine || viewer?.admin != true || it.opt("user_id") == viewer.id }
    val total = if (lane == RequestLane.History) result.optInt("total", -1).takeIf { it >= rows.size } else null
    return RequestActivity(rows.map { it.entry(viewer, lane, page, filter) }, page, pages, viewer?.admin == true, total)
}

internal suspend fun DroppedNeedle.Session.checkRequest(handle: RequestHandle) {
    val current = requestActivity(handle.lane, handle.page, handle.filter).items.mapNotNull { it.request }
        .singleOrNull { it.id == handle.id && it.kind == handle.kind }
    if (current != handle) throw RequestChanged()
}

suspend fun DroppedNeedle.Session.changeRequest(handle: RequestHandle, action: RequestAction) {
    require(action in handle.actions)
    if (action == RequestAction.SearchNow && !supportsDN36()) throw RequestChanged()
    checkRequest(handle)
    val path = when (action) {
        RequestAction.Approve -> listOf("approvals", handle.id, "approve")
        RequestAction.Reject -> listOf("approvals", handle.id, "reject")
        RequestAction.Retry -> listOf("retry", handle.id)
        RequestAction.SearchNow -> listOf("active", handle.id, "dispatch-now")
        else -> listOf("active", handle.id)
    }
    val delete = action == RequestAction.Withdraw || action == RequestAction.Cancel
    val reply = mutate(if (delete) "DELETE" else "POST", listOf("requests") + path,
        if (delete || action == RequestAction.SearchNow) null else JSONObject(),
        if (action == RequestAction.SearchNow) emptyMap() else mapOf("kind" to handle.kind))
    if (reply.status != 200 || reply.json().opt("success") != true) throw RequestChanged()
}
