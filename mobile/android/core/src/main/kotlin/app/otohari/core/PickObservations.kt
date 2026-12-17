package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

fun WeeklyAlbum.isShown(active: Boolean, area: Float, visibleArea: Float): Boolean =
    weekly && group != null && active && area.isFinite() && area > 0 && visibleArea >= area * 0.5f

internal enum class PickEvent { Shown, Opened, Sampled }

/** Each login probes only with a genuine event. Forget drains any running write and invalidates waiting ones. */
internal class PickObservations {
    private val gate = Mutex()
    private var unavailable = false
    private var day: Long? = null
    private val seen = mutableSetOf<String>()
    @Volatile private var epoch = 0L

    suspend fun send(id: String, event: PickEvent, today: Long, post: suspend () -> Int) {
        val generation = epoch
        gate.withLock {
            if (unavailable || generation != epoch) return
            if (event == PickEvent.Shown && today == day && id in seen) return
            when (try { post() } catch (_: IOException) { return }) {
                404, 405, 501 -> unavailable = true
                in 200..299 -> if (event == PickEvent.Shown) {
                    if (today != day) seen.clear()
                    day = today
                    seen.add(id)
                }
            }
        }
    }

    suspend fun forget(delete: suspend () -> Reply): Reply = gate.withLock {
        delete().also { if (it.status == 204) { epoch++; seen.clear() } }
    }
}

internal suspend fun DroppedNeedle.Session.reportPick(album: WeeklyAlbum, event: PickEvent,
                                                     today: Long = System.currentTimeMillis() / 86_400_000L) {
    if (!album.weekly || album.group == null) return
    val id = checkedGroup(album)
    observations.send(id, event, today) {
        mutate("POST", listOf("discover", "picks", "events"),
            JSONObject().put("event", event.name.lowercase()).put("release_group_mbid", id)).status
    }
}

suspend fun DroppedNeedle.Session.reportShown(album: WeeklyAlbum) = reportPick(album, PickEvent.Shown)
suspend fun DroppedNeedle.Session.reportOpened(album: WeeklyAlbum) = reportPick(album, PickEvent.Opened)
suspend fun DroppedNeedle.Session.reportSample(album: WeeklyAlbum) = reportPick(album, PickEvent.Sampled)
