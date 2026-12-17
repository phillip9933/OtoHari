package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** DN has one resume slot per account. Named queues and playback policy stay on this device. */
class AccountQueue internal constructor(
    internal val session: Any, val snapshot: QueueSnapshot?, val changedAt: Long, private val changedBy: String
) {
    internal fun matches(other: AccountQueue) = session === other.session &&
        changedAt == other.changedAt && changedBy == other.changedBy && snapshot == other.snapshot
}

class AccountQueueChanged : IOException()
class AccountQueueUnconfirmed : IOException()

private const val lastPosition = 604800000L
private fun String.queueID() = isNotBlank() && this != "." && this != ".." && none { it.isISOControl() || it in "/\\%" }

val QueueSnapshot.canShareOnDN get() = windowStart == 0 && next == null && station == null && tracks.size in 1..500 &&
    index in tracks.indices && offsetMs in 0..lastPosition && tracks.all { it.id.queueID() }

private fun JSONObject.queueNumber(key: String): Long = when (val number = opt(key)) {
    is Long -> number
    is Int -> number.toLong()
    else -> throw IOException()
}.also { require(it >= 0) }

suspend fun DroppedNeedle.Session.accountQueue(): AccountQueue? {
    val response = mutate("GET", listOf("me", "play-queue"))
    if (response.status in listOf(404, 405, 501)) return null
    if (response.status != 200) throw IOException()
    val json = response.json()
    val changed = json.queueNumber("changed_at")
    val by = json.opt("changed_by") as? String ?: throw IOException()
    val position = json.queueNumber("position_ms")
    require(position <= lastPosition)
    val items = json.getJSONArray("tracks")
    require(items.length() <= 500)
    if (items.length() == 0) {
        require(json.isNull("current_index") && position == 0L)
        return AccountQueue(sessionScope, null, changed, by)
    }
    val index = json.queueNumber("current_index")
    require(index < items.length())
    val tracks = List(items.length()) { i ->
        val row = items.getJSONObject(i)
        for (key in listOf("id", "title", "artist_name", "album_id", "album_title")) require(row.opt(key) is String)
        row.libraryTrack().also { require(it.id.queueID() && it.albumId.queueID()) }
    }
    return AccountQueue(sessionScope, QueueSnapshot(tracks, index.toInt(), position, 0, null), changed, by)
}

suspend fun DroppedNeedle.Session.recheckQueue(before: AccountQueue): AccountQueue {
    if (sessionScope !== before.session) throw AccountQueueChanged()
    return accountQueue()?.takeIf { before.matches(it) } ?: throw AccountQueueChanged()
}

// This route has no conditional PUT. Recheck the observed queue, write once and verify
// the returned timestamp and playable occurrence sequence. Never retry an uncertain save.
suspend fun DroppedNeedle.Session.saveAccountQueue(before: AccountQueue, source: QueueSnapshot): AccountQueue {
    require(source.canShareOnDN)
    val ids = source.tracks.map { it.id }
    val body = JSONObject().put("track_ids", JSONArray(ids)).put("current_index", source.index)
        .put("position_ms", source.offsetMs)
    recheckQueue(before)
    currentCoroutineContext().ensureActive()
    val response = mutate("PUT", listOf("me", "play-queue"), body)
    if (response.status == 409 || response.status == 412) throw AccountQueueChanged()
    if (response.status != 200) throw AccountQueueUnconfirmed()
    val changed = response.json().queueNumber("changed_at")
    currentCoroutineContext().ensureActive()
    val result = accountQueue() ?: throw AccountQueueUnconfirmed()
    val saved = result.snapshot ?: throw AccountQueueUnconfirmed()
    if (changed == 0L || result.changedAt != changed || saved.index != source.index ||
        saved.offsetMs != source.offsetMs || saved.tracks.map { it.id } != ids) throw AccountQueueUnconfirmed()
    return result
}
