package app.otohari.core

import org.json.JSONObject

/** One occurrence, including when a song repeats. Seeking changes position, never heard time. */
class Listen(private val id: String, private val offline: Offline? = null) {
    // Capture the route once. A reconnect cannot turn an offline play into live progress or vice versa.
    class Offline(val track: Track, val timestamp: Long, val revision: Long)

    enum class Kind(val endpoint: String) { Start("start"), Progress("progress"), Stop("stop") }
    class Event(val kind: Kind, val body: JSONObject, val offlineRevision: Long? = null)
    private var since: Long? = null
    private var last = 0L
    private var heard = 0.0
    private var rate = 1f
    private var duration = 0L
    private var started = false
    private var finished = false

    fun sample(now: Long, position: Long, length: Long, playing: Boolean, stop: Boolean = false,
               ended: Boolean = false, speed: Float = 1f): Event? {
        if (finished) return null
        if (stop) finished = true
        if (!started && (!playing || stop)) return null
        if (length > 0) duration = length
        val wasPlaying = since != null
        since?.let { heard += (now - it).coerceAtLeast(0) * rate.toDouble() }
        rate = speed.takeIf { it in 0.5f..2f } ?: 1f
        since = if (playing && !stop) now else null
        val kind = when {
            stop -> Kind.Stop
            !started -> Kind.Start
            playing != wasPlaying || (playing && now - last >= 5000) -> Kind.Progress
            else -> return null
        }
        last = now
        started = true
        val at = if (ended && duration > 0) duration else position.coerceAtLeast(0)
        if (offline != null) {
            if (!stop || offline.revision % 2 != 0L || id != offline.track.id) return null
            val completed = app.droppedneedle.mobile.completedPlay(offline.track, duration, heard.toLong(), at,
                offline.timestamp) ?: return null
            return Event(Kind.Stop, completed, offline.revision)
        }
        val body = JSONObject().put("track_id", id).put("source", "local").put("position_ms", at)
        if (duration > 0) body.put("duration_ms", duration)
        if (kind == Kind.Progress) body.put("is_paused", !playing)
        if (kind == Kind.Stop) {
            val qualifies = duration > 0 && heard > 0 &&
                (heard > duration * .9 || heard >= maxOf(duration / 2, duration - 1000))
            body.put("ignore_scrobble", !qualifies)
        }
        return Event(kind, body)
    }
}
