package app.otohari.core

import org.json.JSONObject
import java.io.IOException

enum class SetDay { Monday, Tuesday, Wednesday, Thursday, Friday, Saturday, Sunday }

enum class PickDepth(val code: String, val label: String, val explanation: String) {
    Familiar("home_ground", "Home ground", "Lean toward familiar, more widely played artists."),
    Balanced("next_door", "Next door", "Balance familiar sounds and new artists."),
    Adventurous("far_out", "Far out", "Explore artists fewer people play.")
}

data class DiscoverPreferences(val day: SetDay, val depth: PickDepth, val playlists: Boolean)

private fun JSONObject.preferences(): DiscoverPreferences? {
    if (keys().asSequence().toSet() != setOf("set_day", "depth", "app_playlists")) return null
    val day = SetDay.entries.find { it.name.lowercase() == opt("set_day") } ?: return null
    val depth = PickDepth.entries.find { it.code == opt("depth") } ?: return null
    return DiscoverPreferences(day, depth, opt("app_playlists") as? Boolean ?: return null)
}

private val prefsEndpoint = listOf("discover", "prefs")

suspend fun DroppedNeedle.Session.discoverPreferences(): DiscoverPreferences? {
    val response = mutate("GET", prefsEndpoint)
    if (response.status in listOf(404, 405, 501)) return null
    if (response.status != 200) throw IOException()
    return response.json().preferences()
}

suspend fun DroppedNeedle.Session.saveDiscoverPreferences(original: DiscoverPreferences, draft: DiscoverPreferences) {
    if (draft == original) return
    // DN replaces all three fields, including the one that can remove generated playlists.
    if (discoverPreferences() != original) throw AnswerChanged()
    val body = JSONObject().put("set_day", draft.day.name.lowercase())
        .put("depth", draft.depth.code).put("app_playlists", draft.playlists)
    val reply = mutate("PUT", prefsEndpoint, body)
    if (reply.status != 200 || reply.json().preferences() != draft) throw IOException()
}
