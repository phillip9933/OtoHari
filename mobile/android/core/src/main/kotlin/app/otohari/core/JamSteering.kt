package app.otohari.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

// DN accepts another request after five seconds. Only compare DN timestamps.
val Jam.steeringWaitMs: Long? get() {
    val request = asked ?: return null
    val now = clock?.now ?: return null
    if (!canSteer || request.songId != upcoming.first().id) return null
    return 5000L - (now - request.atMs).coerceIn(0, 5000)
}

fun Jam.seekTarget(forward: Boolean): Long? {
    val time = clock ?: return null
    val length = upcoming.first().track?.durationSeconds?.takeIf { it > 0 && it <= 604800 }
        ?.let { (it * 1000).toLong() } ?: return null
    if (!canSteer || (steeringWaitMs ?: 0) > 0) return null
    val position = time.position + (time.now - time.at).coerceIn(0, 604800000)
    if (position >= length) return null
    return if (forward) (position + 15000).takeIf { it < length }
        else (position - 15000).coerceAtLeast(0).takeIf { it < position }
}

// The ask endpoint also returns HTTP 200 when a concurrent request wins the lock.
// Verify its receipt without resending, even if the host acts before our read-back.
internal suspend fun DroppedNeedle.Session.steerJam(page: JamPage, shown: Jam, jam: Jam, action: JamAction): JamPage {
    val song = jam.upcoming.first().id
    if (!jam.canSteer || !shown.canSteer || jam.playerID != shown.playerID ||
        song != shown.upcoming.first().id || (jam.steeringWaitMs ?: 0) > 0) throw JamChanged()
    val command = when (action) {
        is JamAction.Skip -> if (action.forward) "next" else "previous"
        is JamAction.Seek -> "seek"
        else -> throw JamChanged()
    }
    val body = JSONObject().put("song_id", song).put("does", command)
    if (action is JamAction.Seek) body.put("position_ms", jam.seekTarget(action.forward) ?: throw JamChanged())
    val reply = mutate("POST", listOf("jam", "playing", "ask"), body)
    currentCoroutineContext().ensureActive()
    if (reply.status != 200) throw JamChanged()
    val receipt = reply.json()
    val line = receipt.getJSONObject("playing")
    val ask = line.optJSONObject("asked") ?: throw JamChanged()
    val revision = receipt.getLong("revision")
    val samePosition = if (action is JamAction.Seek) ask.optLong("position_ms", -1) == body.getLong("position_ms")
        else ask.isNull("position_ms")
    if (receipt.getString("id") != jam.id || revision <= jam.revision ||
        line.getString("player") != jam.playerID || line.getLong("song_id") != song ||
        ask.getLong("song_id") != song || ask.getString("does") != command ||
        ask.getLong("at_ms") <= (jam.asked?.atMs ?: 0) || !samePosition) throw JamChanged()
    val result = jams(following = page) ?: throw JamChanged()
    if (result.jam?.id != jam.id || result.jam.revision < revision) throw JamChanged()
    return result
}
