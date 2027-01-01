package app.otohari.core

import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

enum class TransferStage(val label: String) {
    Review("Needs review"), Active("In progress"), Queued("Queued"), Retries("Scheduled retries"), History("Download history")
}

enum class TransferAction(val label: String, val effect: String, internal val route: String) {
    Cancel("Cancel download", "Stop the transfer and its wanted watch?", "cancel"),
    Retry("Retry download", "Ask DN to retry now? Retrying an album clears its source blocklist.", "retry"),
    RetryPinned("Retry pinned edition", "Retry the selected edition and clear this album’s source blocklist?", "retry"),
    RetryAny("Retry any edition", "Allow DN to choose another edition and clear this album’s source blocklist?", "retry"),
    Stop("Stop automatic retries", "Stop scheduled retries and the wanted watch?", "cancel"),
    Next("Try next source", "Leave this source’s queue and try the next match?", "next-source"),
    Import("Retry import", "Check the downloaded files again and import matching tracks?", "reimport"),
    Search("Search manually", "Search for this album on DN and choose a match?", "search"),
    SearchAny("Search any edition", "Search all editions of this album and choose a match?", "search");

    val isSearch get() = this == Search || this == SearchAny
}

// Do not compare updated_at or progress. A download can advance while its confirmation is open.
internal data class TransferTicket(
    val viewer: RequestViewer, val id: String, val owner: String, val group: String, val edition: String?,
    val kind: String, val status: String, val job: String?, val candidate: Int?, val source: String, val peer: String?,
    val artist: String, val album: String, val track: String?, val year: Int?, val created: Double, val attempt: Int,
    val retries: Int, val retryAt: Double?, val recording: String?, val releaseTrack: String?,
    val editionPinned: Boolean?, val origin: String?
) {
    val canBroaden get() = kind == "album" && editionPinned == true && edition != null &&
        origin in setOf("user", "approval", "retry", "wanted", "follow")
}

@ConsistentCopyVisibility
data class TransferReview internal constructor(internal val ticket: TransferTicket, internal val job: String, internal val search: TransferAction?) {
    fun belongsTo(row: ServerDownload) = ticket == row.ticket
}

class ServerDownload internal constructor(
    val id: String, val title: String, val detail: String, val stage: TransferStage, val status: String,
    val progress: Int?, val files: String, val reason: String, val retryAt: Double?, val active: Boolean,
    internal val ticket: TransferTicket?, val actions: List<TransferAction>, val review: TransferReview?, val held: Boolean
)

class AlbumDismissalUnavailable : Exception()

class TransferPage internal constructor(
    val items: List<ServerDownload>, val hasMore: Boolean, internal val viewer: RequestViewer,
    internal val group: String? = null, internal val page: Int = 1, val sourceNotice: String? = null
) {
    val historyAction get() = if (group == null) "Hide history" else "Dismiss album notices"
    val historyScope get() = if (viewer.admin) "for everyone on this server" else "for your account"
    val historyPrompt get() = "Hide finished, stopped and failed downloads " +
        (if (group == null) "" else "for this album only ") + "$historyScope across all pages? " +
        "DN keeps active transfers, scheduled retries and held files. No music is deleted."
    internal val settled = items.filter { it.stage == TransferStage.History }.mapNotNull { it.ticket }
    val canHideHistory = settled.any {
        if (group != null) it.retryAt == null && it.status in setOf("failed", "partial")
        else it.status in setOf("completed", "failed", "partial", "cancelled")
    }
}
data class TransferResult(val message: String, val review: TransferReview? = null)

private val transferID = Regex("[A-Za-z0-9_-]{1,256}")
private fun JSONObject.stringOrNull(key: String) = opt(key) as? String
private fun JSONObject.count(key: String) = (opt(key) as? Int)?.takeIf { it >= 0 }

private fun JSONObject.transfer(viewer: RequestViewer): ServerDownload? {
    val id = getString("id")
    val owner = getString("user_id")
    if (owner.isBlank() || owner != viewer.id && !viewer.admin) return null
    val kind = getString("download_type")
    val status = getString("status")
    val artist = getString("artist_name")
    val album = getString("album_title")
    val track = stringOrNull("track_title")
    val source = getString("source")
    val job = stringOrNull("search_job_id")
    val candidate = count("candidate_index")
    val held = opt("held_for_review") == true
    val waiting = status == "downloading" && opt("remote_queued") == true
    val empty = (opt("downloaded_bytes") as? Number)?.toDouble() == 0.0 && count("files_completed") == 0
    val pending = status == "queued" && !job.isNullOrEmpty() && isNull("candidate_index")
    val failed = status == "partial" || status == "failed"
    val retryAt = (opt("next_retry_at") as? Number)?.toDouble()?.takeIf { it in 0.0..253402300799.0 }
    val scheduled = failed && optInt("retry_max") > 0 && retryAt != null
    val active = status in setOf("queued", "downloading", "processing")
    val stage = when {
        held || pending -> TransferStage.Review
        status == "queued" || waiting && empty -> TransferStage.Queued
        active -> TransferStage.Active
        scheduled -> TransferStage.Retries
        else -> TransferStage.History
    }
    val label = when {
        held -> "Held for review"
        pending -> "Choose a match"
        waiting -> "Waiting for a source"
        status == "queued" && job.isNullOrEmpty() -> "Searching"
        status == "processing" -> "Importing"
        status == "partial" -> "Partly imported"
        status in setOf("downloading", "queued", "failed", "completed", "cancelled") -> status.replaceFirstChar { it.uppercase() }
        else -> "Unknown status"
    }
    val group = mbid("release_group_mbid")
    val edition = mbid("release_mbid")
    val pinned = opt("edition_pinned") as? Boolean
    val peer = stringOrNull("source_username")
    val created = (opt("created_at") as? Number)?.toDouble()
    val attempt = count("attempt_number")
    val retries = count("retry_count")
    val ticket = if (group != null && transferID.matches(id) && opt("held_for_review") == false &&
        kind in setOf("track", "album") && created != null && attempt != null && retries != null &&
        (isNull("edition_pinned") || pinned != null) && (pinned != true || edition != null) &&
        (isNull("release_mbid") || edition != null) && (isNull("candidate_index") || candidate != null) &&
        (isNull("search_job_id") || job != null && transferID.matches(job)) && (isNull("next_retry_at") || retryAt != null)
    ) TransferTicket(viewer, id, owner, group, edition, kind, status, job, candidate, source, peer, artist, album, track,
        count("year"), created, attempt, retries, retryAt, stringOrNull("recording_mbid"), stringOrNull("release_track_mbid"),
        pinned, stringOrNull("origin"))
    else null
    val actions = buildList {
        if (ticket == null) return@buildList
        if (status == "downloading" || status == "queued" && !pending) add(TransferAction.Cancel)
        if (waiting && empty && source == "soulseek" && candidate != null && opt("has_next_source") == true) add(TransferAction.Next)
        if (failed || status == "cancelled") {
            add(if (pinned == true) TransferAction.RetryPinned else TransferAction.Retry)
            if (ticket.canBroaden) add(TransferAction.RetryAny)
            if (kind == "album" && artist.isNotBlank() && album.isNotBlank()) {
                add(TransferAction.Search)
                if (ticket.canBroaden) add(TransferAction.SearchAny)
            }
            if (failed && retryAt != null) add(TransferAction.Stop)
            if (failed && viewer.admin && job != null && candidate != null && (source == "usenet" || !peer.isNullOrBlank()))
                add(TransferAction.Import)
        }
    }
    val review = if (pending && ticket != null && viewer.mayReview(owner)) TransferReview(ticket, job, null) else null
    val title = track?.takeIf { kind == "track" && it.isNotBlank() } ?: album
    val detail = listOfNotNull(artist, album.takeIf { it != title }, source.removePrefix("plugin:"), stringOrNull("quality_format"),
        if (pinned == true) "Pinned edition" else null, if (owner != viewer.id) "Another listener" else null).filter(String::isNotBlank).joinToString(" · ")
    val files = listOfNotNull(count("files_total")?.takeIf { it > 0 }?.let { optInt("files_completed").toString() + " of $it files" },
        count("files_failed")?.takeIf { it > 0 }?.let { "$it failed" }).joinToString(" · ")
    return ServerDownload(id, title, detail, stage, label, count("progress_percent")?.takeIf { active && it <= 100 && !held && !pending },
        files, optJSONObject("reason")?.stringOrNull("text").orEmpty(), retryAt.takeIf { scheduled && !held },
        active || scheduled, ticket, actions, review, held && transferID.matches(id))
}

private data class TransferRows(val rows: List<JSONObject>, val more: Boolean, val data: JSONObject)

private fun JSONObject.sourceNotice(admin: Boolean): String? {
    val messages = linkedSetOf<String>()
    if (opt("sources_paused") == true) messages += "DN downloads are paused until a source is available."
    if (admin) optJSONArray("client_issues")?.let { issues ->
        for (i in 0 until issues.length()) {
            val issue = issues.optJSONObject(i) ?: continue
            val client = when (issue.opt("client")) {
                "slskd" -> "slskd"
                "sabnzbd" -> "SABnzbd"
                "nzbget" -> "NZBGet"
                "deemix" -> "deemix"
                else -> continue
            }
            val reason = when (issue.opt("kind")) {
                "not_set_up" -> "needs setup"
                "not_signed_in" -> "needs sign-in"
                "unreachable" -> "is unreachable"
                "folder_unusable" -> "can’t use its download folder"
                else -> continue
            }
            messages += "$client $reason."
        }
    }
    return messages.joinToString("\n").ifEmpty { null }
}

private suspend fun DroppedNeedle.Session.transferRows(page: Int, size: Int, filter: Map<String, String>): TransferRows {
    coroutineContext.ensureActive()
    val data = read("downloads/tasks", params = mapOf("page" to page.toString(), "page_size" to size.toString()) + filter)
    val items = data.getJSONArray("items")
    val actual = data.getInt("page_size")
    require(actual in 1..100 && items.length() <= actual && (!data.has("page") || data.getInt("page") == page))
    return TransferRows(List(items.length()) { items.getJSONObject(it) }, items.length() > 0 && ((data.opt("has_more") as? Boolean) ?: (items.length() == actual)), data)
}

// History is newest-first. Keep older active tasks visible even on a busy server.
suspend fun DroppedNeedle.Session.serverDownloads(page: Int = 1, group: String? = null): TransferPage {
    require(page > 0 && (group == null || group.matches(mbid)))
    val viewer = requestViewer() ?: throw RequestChanged()
    val filter = if (group != null) mapOf("release_group_mbid" to group) else emptyMap()
    val (recent, more, data) = transferRows(page, 30, filter)
    if (group != null && recent.any { it.mbid("release_group_mbid") != group }) throw RequestChanged()
    val tasks = recent.mapNotNull { it.transfer(viewer) }.associateByTo(linkedMapOf()) { it.id }
    if (group == null && (page > 1 || more)) for (status in listOf("downloading", "processing", "queued")) {
        val seen = mutableSetOf<String>()
        var index = 1
        do {
            val (rows, next) = transferRows(index++, 100, mapOf("status" to status))
            val before = seen.size
            for (row in rows) {
                if (row.optString("status") != status) continue
                val task = row.transfer(viewer) ?: continue
                seen += task.id
                tasks[task.id] = task
            }
        } while (next && seen.size > before)
    }
    return TransferPage(tasks.values.sortedBy { it.stage }, more, viewer, group, page, data.sourceNotice(viewer.admin))
}

// The confirmation applies to all pages in the chosen album or history scope.
suspend fun DroppedNeedle.Session.hideDownloadHistory(page: TransferPage): Long {
    if (!page.canHideHistory) throw RequestChanged()
    val query = if (page.group != null) {
        if (!supportsAlbumDismissal()) throw AlbumDismissalUnavailable()
        val fresh = serverDownloads(page.page, page.group)
        if (fresh.viewer != page.viewer || fresh.settled != page.settled) throw RequestChanged()
        mapOf("release_group_mbid" to page.group)
    } else {
        if (requestViewer() != page.viewer) throw RequestChanged()
        emptyMap()
    }
    coroutineContext.ensureActive()
    val response = mutate("POST", listOf("downloads", "clear"), query = query)
    if (response.status != 200) throw RequestChanged()
    val count = response.json().opt("cleared")
    return when (count) {
        is Int -> count.toLong()
        is Long -> count
        else -> throw RequestChanged()
    }.also { if (it < 0) throw RequestChanged() }
}

internal suspend fun DroppedNeedle.Session.findTransfer(group: String, id: String): JSONObject {
    var page = 1
    val seen = mutableSetOf<String>()
    do {
        val (rows, next) = transferRows(page++, 100, mapOf("release_group_mbid" to group))
        val previous = seen.size
        val matches = rows.filter { it.getString("id") == id }
        if (matches.isNotEmpty()) return matches.singleOrNull() ?: throw RequestChanged()
        rows.forEach { seen += it.getString("id") }
    } while (next && seen.size > previous)
    throw RequestChanged()
}

private suspend fun DroppedNeedle.Session.current(ticket: TransferTicket): ServerDownload {
    if (requestViewer() != ticket.viewer) throw RequestChanged()
    val row = findTransfer(ticket.group, ticket.id).transfer(ticket.viewer)
    return row?.takeIf { it.ticket == ticket } ?: throw RequestChanged()
}

internal suspend fun DroppedNeedle.Session.checkTransfer(review: TransferReview) {
    val row = current(review.ticket)
    if (if (review.search != null) review.search !in row.actions else row.review != review) throw RequestChanged()
}

suspend fun DroppedNeedle.Session.changeTransfer(row: ServerDownload, action: TransferAction): TransferResult {
    val ticket = row.ticket ?: throw RequestChanged()
    if (action !in row.actions || action !in current(ticket).actions) throw RequestChanged()
    coroutineContext.ensureActive()
    if (action.isSearch) {
        // DN can rank an unpinned search against a reference edition. Older servers only report the ID.
        val edition = ticket.edition.takeUnless { action == TransferAction.SearchAny || ticket.editionPinned == false }
        val body = JSONObject().put("artist_name", ticket.artist).put("album_title", ticket.album)
            .put("release_group_mbid", ticket.group).put("release_mbid", edition).put("year", ticket.year)
        val reply = mutate("POST", listOf("downloads", "search", "album"), body)
        if (reply.status != 200) throw RequestChanged()
        val result = reply.json()
        if (result.optString("status") == "already_in_library") return TransferResult("Already in your library.")
        val job = result.stringOrNull("job_id")
        if (result.optString("status") != "searching" || job == null || !transferID.matches(job)) throw RequestChanged()
        return TransferResult("Search started.", TransferReview(ticket, job, action))
    }
    val body = if (action == TransferAction.Next) JSONObject().put("expected_candidate_index", ticket.candidate) else null
    val query = if (action == TransferAction.RetryAny) mapOf("drop_edition_pin" to "true") else emptyMap()
    val reply = mutate("POST", listOf("downloads", "tasks", ticket.id, action.route), body, query)
    if (reply.status != 200) throw RequestChanged()
    val result = reply.json()
    if (result.opt("success") != true || action.route == "retry" && !transferID.matches(result.stringOrNull("task_id").orEmpty()))
        throw RequestChanged()
    return TransferResult(if (action == TransferAction.Import && result.optString("status") == "partial") "Partly imported." else "Download updated.")
}
