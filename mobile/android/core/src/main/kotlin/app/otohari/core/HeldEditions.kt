package app.otohari.core

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

class HeldEditions internal constructor(internal val entry: HeldEntry, internal val snapshot: EditionSnapshot,
                                        val choices: List<HeldRelease>, val note: String, val partial: Boolean)
class HeldRelease internal constructor(val id: String, val label: String)
internal data class EditionSnapshot(val id: String, val revision: Long, val current: String?, val state: String,
                                    val automatic: Boolean)

@ConsistentCopyVisibility
data class HeldPlan internal constructor(
    internal val entry: HeldEntry, internal val snapshot: EditionSnapshot, internal val release: String,
    val label: String, val summary: String, val tracks: List<String>, val overrideNeeded: Boolean,
    internal val current: Boolean, internal val saved: Boolean,
    private val placements: List<List<String?>>
) {
    val button get() = when {
        saved -> "Retry selected files"
        current -> "Confirm edition and retry"
        else -> "Use edition and retry"
    }
    val automatic get() = !saved && snapshot.automatic
}

private suspend fun DroppedNeedle.Session.identity(entry: HeldEntry): Pair<EditionSnapshot, JSONObject> {
    val id = identifier(requireNotNull(entry.checkAlbum))
    val status = read("library/albums/$id/edition")
    val state = status.getString("state")
    if (status.getString("album_id") != id || state !in setOf("chosen", "confirmed", "unconfirmed", "unmatched", "unidentified") ||
        status.opt("writing") == true || status.opt("identifying") == true) throw RequestChanged()
    return EditionSnapshot(id, status.heldCount("identity_revision"), status.mbid("release_mbid"), state,
        status.opt("files_by_itself") == true) to status
}

suspend fun DroppedNeedle.Session.heldEditions(entry: HeldEntry): HeldEditions {
    require(entry.editionFiles(entry.files.mapTo(hashSetOf()) { it.id }).isNotEmpty())
    val (snapshot, row) = identity(entry)
    val choices = linkedMapOf<String, String>()
    snapshot.current?.let { choices[it] = "Current edition" }
    row.getJSONArray("candidates").objects().forEach { option ->
        val id = option.mbid("release_mbid") ?: return@forEach
        if (id !in choices) choices[id] = option.getString("album_title") + " · " + option.getInt("matched_files") + " matching files"
    }
    val group = row.mbid("release_group_mbid") ?: row.mbid("named_release_group_mbid") ?: entry.group
    var partial = false
    if (group != null) try {
        val item = CatalogItem(CatalogKind.Album, entry.title, entry.artist, "", false, group)
        albumEditions(item).forEach { edition ->
            choices[edition.release] = edition.description + if (edition.release == snapshot.current) " · Current" else ""
        }
    } catch (e: CancellationException) { throw e }
    catch (e: SessionExpired) { throw e }
    catch (_: Exception) { partial = true }
    return HeldEditions(entry, snapshot, choices.map { HeldRelease(it.key, it.value) },
        row.optJSONObject("reason")?.optString("message").orEmpty(), partial)
}

suspend fun DroppedNeedle.Session.heldPlan(options: HeldEditions, release: HeldRelease): HeldPlan {
    require(release in options.choices)
    return heldPlanFor(options.entry, options.snapshot, release.id)
}

private suspend fun DroppedNeedle.Session.heldPlanFor(entry: HeldEntry, snapshot: EditionSnapshot, release: String): HeldPlan {
    val row = read("library/albums/${snapshot.id}/edition/plan", params = mapOf("release_mbid" to release))
    val current = row.opt("is_current") as? Boolean ?: throw RequestChanged()
    if (row.getString("album_id") != snapshot.id || row.mbid("release_mbid") != release ||
        row.heldCount("identity_revision") != snapshot.revision || current != (release == snapshot.current)) throw RequestChanged()
    val counts = listOf("kept", "missing", "extra", "duplicate", "other_version")
    val summary = counts.joinToString(" · ") { key -> row.heldCount(key + "_count").toString() + " " + key.replace('_', ' ') }
    val tracks = row.getJSONArray("tracks").objects().map {
        "${it.getInt("disc_number")}.${it.getInt("position")}  " + it.getString("title") +
            if (it.isNull("local_track_id")) " · Missing" else " · Matched"
    }
    // Matching totals can stay the same when a different file takes a track's place.
    val files = row.getJSONArray("files")
    val local = List(files.length()) { files.getJSONObject(it) }
    val changes = local.mapNotNull { file ->
        val fate = file.getString("fate")
        if (fate !in setOf("extra", "other_version", "duplicate", "keep") ||
            file.getString("local_track_id").isBlank()) throw RequestChanged()
        if (fate == "keep") null else "Library · " + file.getString("title") + " · " + fate.replace('_', ' ')
    }
    fun JSONObject.fields(vararg keys: String) = keys.map { key -> if (isNull(key)) null else get(key).toString() }
    val placements = row.getJSONArray("tracks").objects().map { it.fields("local_track_id", "release_track_mbid", "recording_mbid") } +
        local.map { it.fields("local_track_id", "fate", "edition_disc_number", "edition_position", "matched_by_hand", "match_written") }
    val override = !current && row.heldCount("kept_count") == 0L && local.isNotEmpty()
    val saved = current && snapshot.state in setOf("chosen", "confirmed")
    val label = row.getString("title") + " · " + row.getString("artist_name")
    return HeldPlan(entry, snapshot, release, label, summary, tracks + changes, override, current, saved, placements)
}

/** Edition and retry are separate server writes. Never replay either on an ambiguous receipt. */
suspend fun DroppedNeedle.Session.applyHeldPlan(review: HeldReview, plan: HeldPlan, ids: Set<Long>, useAnyway: Boolean): String {
    val entry = plan.entry
    val targets = entry.editionFiles(ids)
    if (targets.isEmpty() || targets.size != ids.size || entry !in review.entries || useAnyway != plan.overrideNeeded) throw RequestChanged()
    val latest = heldReview(review.task)
    if (!review.matches(latest) || entry !in latest.entries || identity(entry).first != plan.snapshot ||
        heldPlanFor(entry, plan.snapshot, plan.release) != plan) throw RequestChanged()
    if (!plan.saved) {
        val route = listOf("library", "albums", plan.snapshot.id, "edition")
        val body = JSONObject().put("expected_identity_revision", plan.snapshot.revision)
        val result = if (plan.current) heldPost(route + "confirm", body)
        else {
            body.put("release_mbid", plan.release)
            if (useAnyway) body.put("use_anyway", true)
            val response = mutate("PUT", route, body)
            if (response.status != 200) throw RequestChanged()
            response.json().getJSONObject("status")
        }
        if (result.optString("album_id") != plan.snapshot.id || result.mbid("release_mbid") != plan.release ||
            result.optString("state") !in setOf("chosen", "confirmed")) throw RequestChanged()
    }
    return try {
        val answer = heldPost(listOf("held", entry.id.toString(), "import"),
            JSONObject().put("file_ids", JSONArray(targets.map { it.id })))
        heldReceipt(answer)
    } catch (e: CancellationException) { throw e }
    catch (e: SessionExpired) { throw e }
    catch (_: Exception) { "Edition saved. File import couldn’t be confirmed. Check the refreshed list." }
}
