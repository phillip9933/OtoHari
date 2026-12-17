package app.otohari.core

import org.json.JSONObject
import java.io.IOException

enum class AlbumFlameSetting(val key: String, val title: String) {
    Off("off", "Off"), Standouts("standouts", "Album standouts"), All("all", "All flames")
}

private const val flameKey = "track_popularity_flames"
private val appearance = listOf("me", "appearance")

private fun Reply.flameSetting(): AlbumFlameSetting? {
    if (status != 200) throw IOException()
    val raw = json().opt(flameKey)
    return AlbumFlameSetting.entries.firstOrNull { it.key == raw }
}

suspend fun DroppedNeedle.Session.albumFlameSetting(): AlbumFlameSetting? {
    val reply = mutate("GET", appearance)
    return if (reply.status in listOf(404, 405, 501)) null else reply.flameSetting()
}

suspend fun DroppedNeedle.Session.saveAlbumFlameSetting(original: AlbumFlameSetting, next: AlbumFlameSetting) {
    if (original == next) return
    if (albumFlameSetting() != original) throw AnswerChanged()
    val reply = mutate("PUT", appearance, JSONObject().put(flameKey, next.key))
    if (reply.status in listOf(409, 412)) throw AnswerChanged()
    if (reply.flameSetting() != next) throw IOException()
}
