package app.droppedneedle.mobile

import app.otohari.playback.SpeakerChoice
import app.otohari.playback.SpeakerRoom
import app.otohari.playback.SpeakerRooms
import java.io.IOException
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Device-local labels and opaque identities. Never restore a network endpoint from storage. */
internal object SpeakerVisibility {
    const val limit = 128
    private val validKey = Regex("(cast|dlna):[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

    fun encode(rows: List<SpeakerChoice>) = JSONArray().apply {
        for (row in rows) put(JSONObject().put("key", row.key).put("name", row.name).put("kind", row.kind))
    }.toString()

    fun read(text: String?): List<SpeakerChoice> {
        if (text == null || text.length > 131072) return emptyList()
        val array = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until minOf(array.length(), limit)).mapNotNull { i ->
            val row = array.optJSONObject(i) ?: return@mapNotNull null
            val key = row.optString("key")
            val name = row.optString("name")
            val kind = row.optString("kind")
            if (!validKey.matches(key) || name.length !in 1..96 || kind !in listOf("Sonos", "DLNA", "Google Cast"))
                null else SpeakerChoice(key, name, kind)
        }.distinctBy { it.key }
    }
}

/** Controls are scoped to one chooser visit. Re-read the group before moving a room. */
internal class PhoneRooms(directory: SpeakerDirectory, private val active: () -> Boolean) : SpeakerRooms {
    private val devices = directory.rooms
    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        if (!active()) throw IOException("Speaker selection changed.")
    }

    override suspend fun list(): List<SpeakerRoom> = withContext(Dispatchers.IO) {
        checkActive()
        val array = SonosRooms.list(devices)
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            val leaders = item.getJSONArray("leaders")
            SpeakerRoom(item.getString("id"), item.getString("name"), item.optString("coordinator").ifEmpty { null },
                item.getString("groupName"), item.getInt("members"), (0 until leaders.length()).map { leaders.getString(it) }.toSet(),
                item.optInt("volume", -1).takeIf { it in 0..100 })
        }
    }

    override suspend fun volume(room: SpeakerRoom, percent: Int) = withContext(Dispatchers.IO) {
        checkActive()
        if (room.volume == null || percent !in 0..100) throw IOException("Invalid room volume.")
        devices.getValue(room.key).setVolume(percent)
    }

    override suspend fun group(room: SpeakerRoom, leader: SpeakerRoom?) = withContext(Dispatchers.IO) {
        val latest = list().firstOrNull { it.key == room.key }
        if (latest == null || latest.group == null || latest.group != room.group || latest.members != room.members ||
            (latest.group == room.key && latest.members > 1) ||
            (leader != null && (leader.key == room.key || leader.key !in latest.leaders)))
            throw IOException("Group changed.")
        checkActive()
        SonosRooms.group(devices.getValue(room.key), leader?.let { devices.getValue(it.key) })
    }
}
