package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

data class LibraryPermissions(val role: String) {
    val isAdmin: Boolean get() = role == "admin"
    val canCurate: Boolean get() = role == "admin" || role == "trusted"
}

data class LibraryEditionStatus(
    val albumId: String,
    val state: String,
    val identityRevision: Long,
    val releaseMbid: String?,
    val canUndo: Boolean,
    val writing: Boolean,
    val identifying: Boolean,
    val reason: String,
) {
    val busy: Boolean get() = writing || identifying
    val canConfirm: Boolean get() = !busy && state == "unconfirmed" && releaseMbid != null
    val canReset: Boolean get() = !busy && state == "chosen"
    val stateLabel: String
        get() = when (state) {
            "chosen" -> "Chosen edition"
            "confirmed" -> "Confirmed edition"
            "unconfirmed" -> "Unconfirmed best match"
            "unmatched" -> "Unmatched"
            "unidentified" -> "Unidentified"
            "custom" -> "Custom edition"
            "unmanaged" -> "Unmanaged"
            else -> state.replaceFirstChar { it.uppercase() }
        }
}

data class LibraryEditionPlan(
    val status: LibraryEditionStatus,
    val releaseMbid: String,
    val title: String,
    val summary: String,
    val isCurrent: Boolean,
    val overrideNeeded: Boolean,
)

data class EditionApplyResult(
    val status: LibraryEditionStatus?,
    val joinedIntoAlbumId: String?,
    val message: String,
)

data class RemovalReceipt(
    val removalId: String?,
    val albumId: String,
    val removedTrackIds: List<String>,
    val message: String,
)

private fun parseEditionStatus(albumId: String, json: JSONObject): LibraryEditionStatus {
    val rawRevision = json.opt("identity_revision")
    val revision = when (rawRevision) {
        is Number -> rawRevision.toLong()
        is String -> rawRevision.toLongOrNull() ?: throw RequestChanged()
        else -> throw RequestChanged()
    }
    val state = json.optString("state").ifBlank { throw RequestChanged() }
    val release = json.optString("release_mbid").takeIf { it.isNotBlank() }?.lowercase()
    return LibraryEditionStatus(
        albumId = json.optString("album_id").ifBlank { albumId },
        state = state,
        identityRevision = revision,
        releaseMbid = release,
        canUndo = json.optBoolean("can_undo", false),
        writing = json.optBoolean("writing", false),
        identifying = json.optBoolean("identifying", false),
        reason = json.optJSONObject("reason")?.optString("message").orEmpty(),
    )
}

private fun JSONObject.revisionString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return when (val v = opt(key)) {
        is Number -> v.toLong().toString()
        is String -> v.trim().takeIf { it.isNotEmpty() }
        else -> null
    }
}

suspend fun DroppedNeedle.Session.libraryPermissions(): LibraryPermissions {
    if (offlineOnly) return LibraryPermissions("user")
    val me = read("me")
    return LibraryPermissions(me.optString("role", "user").lowercase())
}

suspend fun DroppedNeedle.Session.albumEditionStatus(albumId: String): LibraryEditionStatus? {
    if (offlineOnly || albumId.isBlank()) return null
    val id = identifier(albumId)
    val json = try {
        read("library/albums/$id/edition")
    } catch (e: CancellationException) {
        throw e
    } catch (e: SessionExpired) {
        throw e
    } catch (_: Exception) {
        return null
    }
    return parseEditionStatus(id, json)
}

suspend fun DroppedNeedle.Session.albumEditionPlan(
    status: LibraryEditionStatus,
    releaseMbid: String,
): LibraryEditionPlan {
    val id = identifier(status.albumId)
    val row = read("library/albums/$id/edition/plan", params = mapOf("release_mbid" to releaseMbid))
    val isCurrent = row.optBoolean("is_current", false)
    val counts = listOf("kept", "missing", "extra", "duplicate", "other_version")
    val summary = counts.joinToString(" · ") { key ->
        row.optLong(key + "_count", 0L).toString() + " " + key.replace('_', ' ')
    }
    val files = row.optJSONArray("files")
    val hasFiles = files != null && files.length() > 0
    val overrideNeeded = !isCurrent && row.optLong("kept_count", 0L) == 0L && hasFiles
    val title = listOf(row.optString("title"), row.optString("artist_name"))
        .filter { it.isNotBlank() }
        .joinToString(" · ")
    return LibraryEditionPlan(
        status = status,
        releaseMbid = releaseMbid,
        title = title,
        summary = summary,
        isCurrent = isCurrent,
        overrideNeeded = overrideNeeded,
    )
}

suspend fun DroppedNeedle.Session.applyAlbumEdition(
    plan: LibraryEditionPlan,
    useAnyway: Boolean = false,
): EditionApplyResult {
    val id = identifier(plan.status.albumId)
    val body = JSONObject()
        .put("release_mbid", plan.releaseMbid)
        .put("expected_identity_revision", plan.status.identityRevision)
    if (useAnyway) body.put("use_anyway", true)
    val reply = mutate("PUT", listOf("library", "albums", id, "edition"), body)
    if (reply.status == 409) throw RequestChanged()
    if (reply.status != 200) throw IOException("Edition update failed (${reply.status})")
    val json = reply.json()
    val updated = json.optJSONObject("status")?.let { parseEditionStatus(id, it) }
    val joined = json.optString("joined_into_album_id").takeIf { it.isNotBlank() }
    val message = if (joined != null) "Edition changed and merged with an existing library copy." else "Edition updated on DroppedNeedle."
    return EditionApplyResult(updated, joined, message)
}

suspend fun DroppedNeedle.Session.confirmAlbumEdition(status: LibraryEditionStatus): LibraryEditionStatus {
    val id = identifier(status.albumId)
    val body = JSONObject().put("expected_identity_revision", status.identityRevision)
    val reply = mutate("POST", listOf("library", "albums", id, "edition", "confirm"), body)
    if (reply.status == 409) throw RequestChanged()
    if (reply.status != 200) throw IOException("Edition confirm failed (${reply.status})")
    val json = reply.json()
    return parseEditionStatus(id, json.optJSONObject("status") ?: json)
}

suspend fun DroppedNeedle.Session.undoAlbumEdition(status: LibraryEditionStatus): LibraryEditionStatus {
    val id = identifier(status.albumId)
    val body = JSONObject().put("expected_identity_revision", status.identityRevision)
    val reply = mutate("POST", listOf("library", "albums", id, "edition", "undo"), body)
    if (reply.status == 409) throw RequestChanged()
    if (reply.status != 200) throw IOException("Edition undo failed (${reply.status})")
    val json = reply.json()
    return parseEditionStatus(id, json.optJSONObject("status") ?: json)
}

suspend fun DroppedNeedle.Session.resetAlbumEdition(status: LibraryEditionStatus): LibraryEditionStatus {
    val id = identifier(status.albumId)
    val reply = mutate(
        "DELETE",
        listOf("library", "albums", id, "edition"),
        query = mapOf("expected_identity_revision" to status.identityRevision.toString()),
    )
    if (reply.status == 409) throw RequestChanged()
    if (reply.status != 200) throw IOException("Edition reset failed (${reply.status})")
    val json = reply.json()
    return parseEditionStatus(id, json.optJSONObject("status") ?: json)
}

// Only a conflict on the exact reviewed item can lead to a second, admin-only prompt.
// Bind the confirmation to this login, the revisions and all deletion options.
class SharedRemoval internal constructor(
    internal val session: DroppedNeedle.Session, internal val path: List<String>,
    internal val options: Map<String, String>, val canConfirm: Boolean
) : IOException() {
    private val used = java.util.concurrent.atomic.AtomicBoolean()
    internal fun claim() = used.compareAndSet(false, true)
}

private suspend fun DroppedNeedle.Session.removeFile(
    path: List<String>, options: Map<String, String>, admin: Boolean, confirmation: SharedRemoval?
): Reply {
    if (offlineOnly) throw RequestChanged()
    if (confirmation != null && (!admin || !confirmation.canConfirm || confirmation.session !== this ||
            confirmation.path != path || confirmation.options != options || !confirmation.claim())) throw RequestChanged()
    val query = if (confirmation == null) options else options + ("for_everyone" to "true")
    val reply = mutate("DELETE", path, query = query)
    if (reply.status == 409) {
        val code = runCatching { reply.json().optJSONObject("error")?.optString("code") }.getOrNull()
        if (code == "OTHERS_HAVE_IT" && confirmation == null) throw SharedRemoval(this, path, options, admin)
        throw RequestChanged()
    }
    return reply
}

suspend fun DroppedNeedle.Session.removeLibraryTrack(track: Track, confirmation: SharedRemoval? = null): RemovalReceipt {
    val permissions = libraryPermissions()
    if (!permissions.canCurate) throw IOException("Curator permission required")
    val id = identifier(track.id)
    val detail = read("library/tracks/$id")
    val revision = detail.revisionString("row_revision") ?: throw RequestChanged()
    val reply = removeFile(listOf("library", "tracks", id),
        mapOf("expected_revision" to revision, "delete_file" to "true"), permissions.isAdmin, confirmation)
    if (reply.status !in 200..204) throw IOException("Remove track failed (${reply.status})")
    val json = if (reply.bytes.isNotEmpty()) runCatching { reply.json() }.getOrNull() else null
    val removalId = json?.revisionString("removal_id")
    val albumId = json?.optString("album_id")?.takeIf { it.isNotBlank() } ?: track.albumId
    val removedIds = buildList {
        val arr = json?.optJSONArray("removed_track_ids")
        if (arr != null) {
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
        }
        if (isEmpty()) add(track.id)
    }
    return RemovalReceipt(
        removalId = removalId,
        albumId = albumId,
        removedTrackIds = removedIds,
        message = "Moved “${track.title}” to DroppedNeedle’s recycle bin.",
    )
}

suspend fun DroppedNeedle.Session.removeLibraryAlbum(
    albumId: String,
    title: String,
    stopWanted: Boolean,
    confirmation: SharedRemoval? = null,
): RemovalReceipt {
    if (!libraryPermissions().isAdmin) throw IOException("Admin permission required")
    val id = identifier(albumId)
    val detail = read("library/albums/$id")
    val rowRev = detail.revisionString("row_revision") ?: throw RequestChanged()
    val listRev = detail.revisionString("listing_revision") ?: throw RequestChanged()
    val reply = removeFile(listOf("library", "albums", id), mapOf(
        "expected_revision" to rowRev, "expected_listing_revision" to listRev,
        "delete_files" to "true", "stop_wanted" to stopWanted.toString(),
    ), admin = true, confirmation = confirmation)
    if (reply.status !in 200..204) throw IOException("Remove album failed (${reply.status})")
    val json = if (reply.bytes.isNotEmpty()) runCatching { reply.json() }.getOrNull() else null
    val removalId = json?.revisionString("removal_id")
    val removedIds = buildList {
        val arr = json?.optJSONArray("removed_track_ids")
        if (arr != null) {
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
        }
    }
    return RemovalReceipt(
        removalId = removalId,
        albumId = id,
        removedTrackIds = removedIds,
        message = "Moved “$title” to DroppedNeedle’s recycle bin.",
    )
}

suspend fun DroppedNeedle.Session.putBackRemoval(receipt: RemovalReceipt): String {
    val removalId = receipt.removalId?.takeIf { it.isNotBlank() } ?: throw RequestChanged()
    val albumId = identifier(receipt.albumId)
    val reply = mutate("POST", listOf("library", "albums", albumId, "removals", identifier(removalId), "put-back"))
    if (reply.status == 409) throw RequestChanged()
    if (reply.status !in 200..204) throw IOException("Put back failed (${reply.status})")
    return "Restored from DroppedNeedle’s recycle bin."
}
