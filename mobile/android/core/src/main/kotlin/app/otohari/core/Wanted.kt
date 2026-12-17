package app.otohari.core

import org.json.JSONObject

enum class WatchAction(val label: String, val effect: String, internal val route: String?) {
    Check("Check now", "Ask DroppedNeedle to check for matches soon.", "resume"),
    Stop("Stop watching", "Pause future checks until resumed.", "stop"),
    Resume("Resume watching", "Start checking for this release again.", "resume"),
    Seen("Mark matches as seen", "Clear the new match count.", "seen"),
    Remove("Remove watch", "Remove the watch and stop future checks.", null)
}

@ConsistentCopyVisibility
data class WantedRow internal constructor(
    val id: String, val title: String, val detail: String, val status: String, val due: Long?,
    internal val state: String, internal val owner: String?, internal val created: Long?,
    internal val viewer: RequestViewer?, private val matches: Long, private val artist: String
) {
    // Never forward an admin's "For <listener>" attribution to a sample provider.
    val album get() = CatalogItem(CatalogKind.Album, title, artist, "", false, group = id)
    val actions: List<WatchAction> get() {
        if (viewer == null || created == null || state !in listOf("watching", "stopped", "fulfilled") ||
            (viewer.admin && owner.isNullOrBlank()) || (!viewer.admin && owner != null && owner != viewer.id))
            return emptyList()
        return buildList {
            if (state == "watching") { add(WatchAction.Check); add(WatchAction.Stop) }
            if (state == "stopped") add(WatchAction.Resume)
            if (matches > 0) add(WatchAction.Seen)
            add(WatchAction.Remove)
        }
    }
}

class WantedList internal constructor(val watches: List<WantedRow>, val retries: List<WantedRow>, val admin: Boolean) {
    internal val finished = watches.filter { it.state != "watching" }.associateBy { it.id }
    val canClear get() = finished.isNotEmpty() && finished.values.all { it.actions.isNotEmpty() }
}

private fun JSONObject.wantedRow(viewer: RequestViewer?, retry: Boolean): WantedRow {
    fun text(key: String) = (opt(key) as? String)?.trim().orEmpty()
    fun number(key: String) = (opt(key) as? Number)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }
    val state = if (retry) "retry" else text("state")
    val matches = number("new_candidate_count") ?: 0
    val detail = listOf(text("artist_name"), number("year")?.toString().orEmpty(),
        if (viewer?.admin == true && text("user_name").isNotEmpty()) "For " + text("user_name") else "")
        .filter(String::isNotEmpty).joinToString(" · ")
    val status = buildList {
        add(when (state) {
            "watching" -> "Watching"
            "stopped" -> "Stopped"
            "fulfilled" -> "Found"
            "retry" -> "Retries " + (number("retry_count") ?: 0) + " / " + (number("max_attempts") ?: "–")
            else -> "Status unavailable"
        })
        if (text("kind") == "partial") add("Missing tracks")
        if (matches > 0) add(if (matches == 1L) "1 new match" else "$matches new matches")
        if (state == "watching") {
            number("check_count")?.let { add(if (it == 1L) "1 check" else "$it checks") }
            when (text("last_outcome")) {
                "quiet" -> add("No copies")
                "outside_settings" -> add("Outside download settings")
                "error" -> add("Last check failed")
                "dispatched" -> add("Download started")
            }
        }
    }.joinToString(" · ")
    val due = when (state) {
        "watching" -> number("next_check_at")
        "retry" -> number("next_retry_at")
        else -> null
    }?.takeIf { it in 1..253402300799L }
    return WantedRow(requireNotNull(mbid("musicbrainz_id")), text("album_title").ifEmpty { "Untitled" },
        detail, status, due, state, if (has("user_id")) text("user_id") else null, number("created_at"), viewer, matches, if (text("album_title").isEmpty()) "" else text("artist_name"))
}

suspend fun DroppedNeedle.Session.wanted(): WantedList {
    val viewer = requestViewer()
    val reply = read("requests/wanted")
    fun rows(key: String): List<WantedRow> {
        val items = reply.getJSONArray(key)
        val result = List(items.length()) { items.getJSONObject(it).wantedRow(viewer, key == "retrying") }
        require(result.distinctBy { it.id }.size == result.size)
        return result
    }
    val watches = rows("items")
    require(reply.getInt("count") == watches.size)
    return WantedList(watches, rows("retrying"), viewer?.admin == true)
}

suspend fun DroppedNeedle.Session.changeWatch(row: WantedRow, action: WatchAction) {
    require(action in row.actions)
    if (wanted().watches.singleOrNull { it.id == row.id } != row) throw RequestChanged()
    val path = listOf("requests", "wanted", row.id)
    val reply = action.route?.let { mutate("POST", path + it, JSONObject()) } ?: mutate("DELETE", path)
    if (reply.status != 200) throw RequestChanged()
    val data = reply.json()
    if (if (action == WatchAction.Remove) data.opt("removed") != 1 else data.opt("success") != true)
        throw RequestChanged()
}

suspend fun DroppedNeedle.Session.clearFinishedWatches(list: WantedList) {
    require(list.canClear)
    if (wanted().finished != list.finished) throw RequestChanged()
    val reply = mutate("POST", listOf("requests", "wanted", "clear-finished"), JSONObject())
    if (reply.status != 200 || reply.json().opt("removed") != list.finished.size) throw RequestChanged()
}
