package app.droppedneedle.mobile

import app.otohari.core.Track
import okhttp3.Call
import okhttp3.HttpUrl
import org.json.JSONObject
import org.json.JSONException

internal fun retryOffline(http: Call.Factory, url: HttpUrl, token: String, body: String,
                          sentAtMs: Long = System.currentTimeMillis(), allowed: () -> Boolean): Boolean {
    // DN 3.5 corrects clock skew at submission. Retries keep the original start in seconds.
    val payload = try { JSONObject(body).put("sent_at_ms", sentAtMs).toString() }
        catch (_: JSONException) { return false }
    return OfflineScrobble.retryRequired(http, url, token, payload, allowed)
}

internal fun completedPlay(track: Track, duration: Long, heard: Long, position: Long, timestamp: Long) =
    if (OfflineScrobble.qualifies(duration, heard, position))
        OfflineScrobble.play(track.id, track.title, track.artist, track.album, duration, timestamp)
    else null
