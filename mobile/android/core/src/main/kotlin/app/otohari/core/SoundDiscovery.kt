package app.otohari.core

import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class SoundAlbum(val pin: Pin, val match: Int?, val tags: List<String>)
data class ClockMix(val name: String, val current: Boolean, val tracks: List<Track>)
data class ListeningClock(val hours: List<Int>, val mixes: List<ClockMix>, val reason: InterfaceLabel?)
data class SonicRoute(val tracks: List<Track>, val smoothness: List<Int?>, val weakest: Int?)
data class SoundPoint(val album: String, val x: Float, val y: Float, val tag: Int)
data class SoundRegion(val label: String, val x: Float, val y: Float)

class AlbumMap internal constructor(val points: List<SoundPoint>, val regions: List<SoundRegion>) {
    // Keep only the closest neighbourhood, without sorting the whole library per tap.
    fun nearby(x: Float, y: Float): List<String> {
        fun distance(p: SoundPoint) = (p.x - x) * (p.x - x) + (p.y - y) * (p.y - y)
        val best = java.util.PriorityQueue<SoundPoint>(12, compareByDescending(::distance))
        for (point in points) {
            if (best.size == 12) {
                if (distance(point) >= distance(best.element())) continue
                best.remove()
            }
            best.add(point)
        }
        return best.sortedBy(::distance).map { it.album }
    }
}

private fun JSONObject.albums(): List<SoundAlbum> = getJSONArray("albums").objects().mapNotNull { row ->
    val id = row.optionalID("album_id") ?: return@mapNotNull null
    val title = (row.opt("title") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    if (row.opt("playable") != true || row.opt("place") !in listOf("yours", "on_server")) return@mapNotNull null
    val tags = row.optJSONArray("top_tags")
    SoundAlbum(Pin(Kind.Album, id, title, row.opt("artist_name") as? String ?: ""),
        (row.opt("match_pct") as? Int)?.takeIf { it in 0..100 },
        List(minOf(3, tags?.length() ?: 0)) { tags?.opt(it) as? String }.filterNotNull())
}.distinctBy { it.pin.id }

private fun JSONObject.playable() = getJSONArray("tracks").objects().mapNotNull(::playableSoundTrack).distinctBy { it.id }
private fun DroppedNeedle.Session.onlineSound() { if (offlineOnly) throw SoundUnavailable() }

suspend fun DroppedNeedle.Session.albumsByEar(id: String, place: AlbumPlace? = null): List<SoundAlbum> {
    onlineSound()
    val view = if (place == AlbumPlace.Server && libraryAccess?.restricted == false) "server" else "mine"
    val doc = read("library/albums/" + identifier(id) + "/similar-by-ear", params = mapOf("view" to view, "limit" to "6"))
    require(doc.opt("album_id") == id)
    return doc.albums().filterNot { it.pin.id == id }.take(6)
}

suspend fun DroppedNeedle.Session.listeningClock(): ListeningClock {
    onlineSound()
    val doc = read("sound/clock", params = mapOf("tz" to TimeZone.getDefault().id))
    val bins = doc.getJSONArray("hourly_plays")
    require(bins.length() == 24)
    val hours = List(24) { (bins.get(it) as Int).also { count -> require(count >= 0) } }
    val mixes = doc.getJSONArray("mixes").objects().mapNotNull { mix ->
        val tracks = mix.playable()
        val name = (mix.opt("name") as? String)?.takeIf { it.isNotBlank() }
        if (tracks.isEmpty() || name == null) null else ClockMix(name, mix.opt("slot") == doc.getString("current_slot"), tracks)
    }
    val reason = when (doc.optJSONObject("status")?.optString("state")) {
        "collecting" -> InterfaceLabel.EarCollect
        "steady" -> InterfaceLabel.EarSteady
        else -> null
    }
    return ListeningClock(hours, mixes.sortedByDescending { it.current }, reason)
}

private suspend fun DroppedNeedle.Session.soundPost(route: String, body: JSONObject): JSONObject {
    onlineSound()
    val reply = mutate("POST", listOf("sound") + route.split('/'), body.put("view", "mine"))
    if (reply.status != 200) throw SoundUnavailable()
    return reply.json()
}

suspend fun DroppedNeedle.Session.sonicJourney(from: String, to: String, steps: Int): SonicRoute {
    require(from != to && steps in 3..30)
    val doc = soundPost("journey", JSONObject().put("from_track_id", identifier(from))
        .put("to_track_id", identifier(to)).put("steps", steps))
    val rows = doc.getJSONArray("steps")
    if (rows.length() !in 2..30) throw SoundUnavailable()
    val tracks = List(rows.length()) { playableSoundTrack(rows.getJSONObject(it)) ?: throw SoundUnavailable() }
    require(tracks.first().id == from && tracks.last().id == to && tracks.distinctBy { it.id }.size == tracks.size)
    return SonicRoute(tracks, List(rows.length()) { i ->
        (rows.getJSONObject(i).opt("smoothness_pct") as? Int)?.takeIf { i > 0 && it in 0..100 }
    }, doc.optInt("weakest_hop_index").takeIf { it in 1 until tracks.size })
}

private fun Int.coordinate(): Float { require(this in 0..65535); return this / 65535f }

suspend fun DroppedNeedle.Session.albumMap(): AlbumMap = withContext(Dispatchers.Default) {
    onlineSound()
    val doc = read("sound/map", params = mapOf("view" to "mine"))
    val ids = doc.getJSONArray("album_ids")
    val xs = doc.getJSONArray("xs")
    val ys = doc.getJSONArray("ys")
    val palette = doc.getJSONArray("primary_tags")
    val n = ids.length()
    require(n <= 100_000 && listOf(xs, ys, palette).all { it.length() == n })
    val seen = HashSet<String>()
    val points = List(n) { index ->
        val id = identifier(ids.get(index) as String)
        require(seen.add(id))
        SoundPoint(id, (xs.get(index) as Int).coordinate(), (ys.get(index) as Int).coordinate(),
            (palette.get(index) as Int).also { require(it in 0..255) })
    }
    val regions = doc.optJSONArray("regions").objects().take(32).map {
        SoundRegion(it.getString("label"), (it.get("x") as Int).coordinate(), (it.get("y") as Int).coordinate())
    }
    AlbumMap(points, regions)
}

private fun selection(ids: List<String>): JSONObject {
    require(ids.size in 1..20 && ids.distinct().size == ids.size)
    return JSONObject().put("album_ids", JSONArray(ids.map { identifier(it) }))
}

suspend fun DroppedNeedle.Session.inspectAlbums(ids: List<String>): List<SoundAlbum> =
    soundPost("map/inspect", selection(ids)).albums().filter { it.pin.id in ids }.sortedBy { ids.indexOf(it.pin.id) }

suspend fun DroppedNeedle.Session.mapTracks(ids: List<String>): List<Track> =
    soundPost("map/tracks", selection(ids).put("shuffle", true).put("limit", 100))
        .playable().filter { it.albumId in ids }.take(100)
