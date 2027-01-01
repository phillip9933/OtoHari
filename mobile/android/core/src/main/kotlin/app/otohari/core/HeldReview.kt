package app.otohari.core

import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

enum class HeldAction(val key: String, val label: String, val effect: String) {
    Import("import", "Import", "Import despite the failed check. DN still compares existing copies."),
    Retry("retry", "Retry import", "Try importing the selected files again."),
    Version("use_this_version", "Use this version", "Replace the library copy with this version, even if its quality is lower. The old copy moves to the recycle bin."),
    Replace("use_this_file", "Use this file", "Replace the library copy. The old copy moves to the recycle bin."),
    Recheck("recheck", "Recheck fingerprint", "DN can import files it identifies."),
    Album("get_from_album", "Get from album", "Request this recording from its album."),
    Match("match", "Match to album", "Import these files into the chosen album."),
    Discard("discard", "Discard", "Delete these held copies. Automatic download retries can resume.")
}

class HeldAlbum internal constructor(val id: String, val label: String)

@ConsistentCopyVisibility
data class HeldFile internal constructor(
    val id: Long, val name: String, val title: String, val detail: String, val reason: String,
    internal val stamp: Long, internal val source: String, internal val task: String, internal val recording: String?,
    internal val cause: String, internal val actions: Set<String>, internal val disc: Int, internal val number: Int,
    private val originalName: String = name
) {
    fun sample(artist: String) = CatalogItem(CatalogKind.Track, title, artist, "Held file", false, heldID = id)
}

@ConsistentCopyVisibility
data class HeldEntry internal constructor(
    val id: Long, val title: String, val artist: String, val origin: String, val expires: Long?,
    val files: List<HeldFile>, val state: String, internal val stamp: Long, internal val recording: String?,
    internal val group: String?, val checkAlbum: String?, internal val curator: Boolean, val ownerName: String = "",
    private val ownerID: String = ""
) {
    fun editionFiles(ids: Set<Long>) = files.filter { curator && state == "held" && checkAlbum != null &&
        origin in listOf("download", "upload", "import_folder") && it.id in ids && it.cause == "album_needs_check" }

    val source get() = when (origin) {
        "download" -> "Download"
        "upload" -> "Upload"
        "import_folder" -> "Import folder"
        else -> "Unknown source"
    }
    fun eligible(ids: Set<Long>, action: HeldAction): List<HeldFile> {
        if (state != "held" || origin !in listOf("download", "upload", "import_folder")) return emptyList()
        val offered = files.filter { file ->
            file.id in ids && when (action) {
                HeldAction.Discard -> true
                HeldAction.Match -> curator
                HeldAction.Album -> action.key in file.actions && (file.recording ?: recording) != null
                else -> action.key in file.actions
            }
        }
        return if (action == HeldAction.Album && offered.size != 1) emptyList() else offered
    }
    fun effect(action: HeldAction) = if (action == HeldAction.Discard && origin == "import_folder")
        "Permanently delete these original files from the import folder." else action.effect
}

class HeldReview internal constructor(val entries: List<HeldEntry>, internal val task: String?,
                                      internal val viewer: String, internal val role: String, internal val owner: Any,
                                      internal val cursors: Set<String>, internal val nextCursor: String?,
                                      val total: Long?) {
    val hasMore get() = nextCursor != null
    val rechecks = if (task != null) emptyList() else entries.filter { entry ->
        entry.eligible(entry.files.mapTo(hashSetOf()) { it.id }, HeldAction.Recheck).isNotEmpty()
    }.take(25)
    val scope get() = if (role == "admin") "All listeners" else "Your files"
    internal fun matches(other: HeldReview) = owner === other.owner && viewer == other.viewer && role == other.role && task == other.task
}

private fun JSONObject.field(key: String) = (opt(key) as? String).orEmpty()
internal fun JSONObject.heldCount(key: String): Long = when (val value = opt(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> throw RequestChanged()
}.also { if (it < 0) throw RequestChanged() }

private fun JSONObject.heldFile(): HeldFile {
    val original = field("original_name").ifBlank { throw RequestChanged() }
    val name = field("display_name").ifBlank { original }
    val artist = listOf(field("evidence_title"), field("evidence_artist")).filter(String::isNotEmpty).joinToString(" · ")
    fun duration(key: String, prefix: String) = (opt(key) as? Number)?.toDouble()?.takeIf { it in 0.0..604800.0 }
        ?.let { prefix + it.roundToInt() + " s" }.orEmpty()
    fun spec(key: String, range: IntRange, unit: String) =
        (opt(key) as? Int)?.takeIf { it in range }?.let { "$it$unit" }.orEmpty()
    val detail = listOf(field("file_format"), spec("bit_depth", 1..64, "-bit"),
        spec("sample_rate", 1..1_536_000, " Hz"), spec("bit_rate", 1..100_000, " kbps"), duration("duration_seconds", "Length "), duration("expected_duration_seconds", "Expected "),
        artist, field("reason_detail")).filter(String::isNotEmpty).joinToString(" · ")
    val reason = listOf(field("reason_text"), field("reason_action")).filter(String::isNotEmpty).joinToString(" ")
    val keys = getJSONArray("actions")
    return HeldFile(heldCount("id").also { require(it > 0) }, name, field("track_title").ifEmpty { name }, detail,
        reason, heldCount("created_at"), field("source"), field("source_task_id"), mbid("recording_mbid"),
        field("reason"), List(keys.length()) { keys.getString(it) }.toSet(), optInt("disc_number", 1), optInt("track_number", 0), original)
}

suspend fun DroppedNeedle.Session.heldReview(task: String? = null): HeldReview = heldPages(task)

suspend fun DroppedNeedle.Session.moreHeld(review: HeldReview): HeldReview =
    heldPages(review.task, previous = review)

// Revalidate only as far as the listener browsed, using fresh cursors rather than a stale page index.
internal suspend fun DroppedNeedle.Session.refreshHeld(review: HeldReview): HeldReview {
    if (review.owner !== sessionScope) throw RequestChanged()
    return heldPages(review.task, pages = review.cursors.size + 1)
}

private suspend fun DroppedNeedle.Session.heldPages(task: String?, previous: HeldReview? = null, pages: Int = 1): HeldReview {
    if (previous != null && (previous.owner !== sessionScope || !previous.hasMore)) throw RequestChanged()
    val me = read("me")
    val viewer = me.field("id")
    val role = me.field("role")
    if (viewer.isEmpty() || role !in listOf("admin", "trusted", "user")) throw RequestChanged()
    val params = buildMap {
        if (task != null) {
            require(task.matches(Regex("[A-Za-z0-9_-]{1,256}")))
            put("task_id", task)
        }
        if (role == "admin") put("all", "true")
    }
    if (previous != null && (previous.viewer != viewer || previous.role != role)) throw RequestChanged()
    val entries = previous?.entries.orEmpty().toMutableList()
    val seen = entries.mapTo(hashSetOf()) { it.id }
    val fileIDs = entries.flatMapTo(hashSetOf()) { entry -> entry.files.map { it.id } }
    val cursors = previous?.cursors.orEmpty().toMutableSet()
    var cursor = previous?.nextCursor
    var total = previous?.total
    for (page in 0 until pages) {
        val query = cursor?.let {
            if (!cursors.add(it)) throw RequestChanged()
            params + ("cursor" to it)
        } ?: params
        val response = read("held", params = query)
        val paged = response.has("items")
        if (paged == response.has("entries") || (!paged && cursor != null)) throw RequestChanged()
        val rows = response.getJSONArray(if (paged) "items" else "entries")
        if (paged && !response.isNull("total")) total = response.heldCount("total")
        cursor = if (response.isNull("next_cursor")) null else {
            val next = response.opt("next_cursor") as? String ?: throw RequestChanged()
            if (!paged || rows.length() == 0 || next.isBlank() || next.length > 8192 || next in cursors)
                throw RequestChanged()
            next
        }
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val id = row.heldCount("id")
            require(id > 0 && seen.add(id))
            val raw = row.getJSONArray("files")
            val files = List(raw.length()) { raw.getJSONObject(it).heldFile() }.onEach { require(fileIDs.add(it.id)) }
                .filter { task == null || it.task == task }.sortedWith(compareBy({ it.disc }, { it.number }, { it.id }))
            if (files.isEmpty()) continue
            entries.add(HeldEntry(id, row.field("album_title").ifBlank { files.first().name.substringAfterLast('/').substringAfterLast('\\') },
                row.field("artist_name"), row.field("origin"), if (row.isNull("expires_at")) null else row.heldCount("expires_at"),
                files, row.field("state"), row.heldCount("created_at"), row.mbid("recording_mbid"), row.mbid("release_group_mbid"),
                row.field("check_album_id").ifEmpty { null }, role != "user",
                if (role == "admin" && row.field("user_id").let { it.isNotBlank() && it != viewer })
                    row.field("user_name").trim().take(128) else "", row.field("user_id")))
        }
        if (cursor == null) break
    }
    return HeldReview(entries, task, viewer, role, sessionScope, cursors, cursor, total)
}

suspend fun DroppedNeedle.Session.heldAlbums(query: String): List<HeldAlbum> {
    require(query.trim().length in 1..256)
    return read("search/albums", params = mapOf("q" to query.trim(), "limit" to "20", "offset" to "0"))
        .getJSONArray("results").objects().mapNotNull { row ->
            val group = row.mbid("musicbrainz_id") ?: return@mapNotNull null
            val title = row.field("title").ifEmpty { return@mapNotNull null }
            HeldAlbum(group, listOf(title, row.field("artist"), row.optInt("year").takeIf { it in 1..9999 }?.toString().orEmpty())
                .filter(String::isNotEmpty).joinToString(" · "))
        }.distinctBy { it.id }.take(20)
}

internal suspend fun DroppedNeedle.Session.heldPost(route: List<String>, body: JSONObject? = null): JSONObject {
    coroutineContext.ensureActive()
    val reply = mutate("POST", route, body)
    if (reply.status != 200) throw RequestChanged()
    return reply.json()
}

suspend fun DroppedNeedle.Session.applyHeld(review: HeldReview, entry: HeldEntry, ids: Set<Long>, action: HeldAction,
                                          album: HeldAlbum? = null): String {
    val files = entry.eligible(ids, action)
    if (entry !in review.entries || files.isEmpty() || files.size != ids.size || (action == HeldAction.Match) != (album != null))
        throw RequestChanged()
    val now = refreshHeld(review)
    if (!review.matches(now) || entry !in now.entries) throw RequestChanged()
    if (action == HeldAction.Album) {
        val recording = files.single().recording ?: entry.recording ?: throw RequestChanged()
        val answer = heldPost(listOf("requests", "tracks", recording, "from-album"))
        if (answer.opt("success") != true) throw RequestChanged()
        return answer.field("message").ifBlank { "Requested from the album." }
    }
    val route = if (action in listOf(HeldAction.Match, HeldAction.Discard, HeldAction.Recheck)) action.key else "import"
    val body = JSONObject().put("file_ids", JSONArray(files.map { it.id }))
    if (album != null) body.put("release_group_mbid", album.id)
    val answer = heldPost(listOf("held", entry.id.toString(), route), body)
    return heldReceipt(answer)
}

internal fun heldReceipt(answer: JSONObject): String {
    val summary = listOf("imported", "discarded", "already_owned", "still_held").mapNotNull { key ->
        answer.heldCount(key).takeIf { it > 0 }?.let { it.toString() + " " + key.replace('_', ' ') }
    }.joinToString(", ").ifEmpty { "No files changed" }
    return (summary + ". " + answer.field("message")).trim()
}

suspend fun DroppedNeedle.Session.recheckHeld(review: HeldReview): String {
    if (review.rechecks.isEmpty()) throw RequestChanged()
    val now = refreshHeld(review)
    if (!review.matches(now) || review.rechecks != now.rechecks) throw RequestChanged()
    val results = heldPost(listOf("held", "recheck"), JSONObject().put("entry_ids", JSONArray(review.rechecks.map { it.id })))
        .getJSONArray("results")
    val eligible = review.rechecks.associate { entry ->
        entry.id to entry.eligible(entry.files.mapTo(hashSetOf()) { it.id }, HeldAction.Recheck).mapTo(hashSetOf()) { it.id }
    }
    val counts = List(results.length()) {
        val row = results.getJSONObject(it)
        if (eligible[row.heldCount("entry_id")]?.remove(row.heldCount("file_id")) != true) throw RequestChanged()
        row.field("status")
    }.groupingBy { it }.eachCount()
    if (counts.keys.any { it !in setOf("imported", "still_held", "error") }) throw RequestChanged()
    return "${counts["imported"] ?: 0} imported · ${counts["still_held"] ?: 0} still held · ${counts["error"] ?: 0} failed"
}
