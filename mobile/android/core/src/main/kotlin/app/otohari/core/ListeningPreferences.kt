package app.otohari.core

import org.json.JSONObject
import java.io.IOException

enum class PlayVisibility(val key: String, val title: String) {
    Offline("offline", "Show me as offline"),
    Hidden("track_hidden", "Show that I’m listening"),
    Full("full", "Show track and artist")
}

enum class DiscoverySource(val key: String, val title: String) {
    ListenBrainz("listenbrainz", "ListenBrainz"), LastFM("lastfm", "Last.fm")
}

enum class ListeningOption(val key: String, val title: String) {
    LastFM("scrobble_to_lastfm", "Scrobble to Last.fm"),
    ListenBrainz("scrobble_to_listenbrainz", "Scrobble to ListenBrainz"),
    Navidrome("navidrome_handles_external_scrobbles", "Let Navidrome forward its own scrobbles"),
    Year("year_review_include_listens", "Include imported ListenBrainz listens in Your Year"),
    Mix("auto_request_personal_mix", "Automatically request my personal mix")
}

private const val sourceKey = "primary_music_source"
private const val visibilityKey = "now_playing_visibility"
private val listeningPath = listOf("me", "scrobble-preferences")

/** Missing values are unsupported, never implicit consent or an editable false. */
data class ListeningPreferences(val visibility: PlayVisibility?, val flags: Map<ListeningOption, Boolean>,
                                val approval: String?, val source: DiscoverySource? = null,
                                val customScrobbling: Boolean? = null) {
    internal fun patch(draft: ListeningPreferences): JSONObject {
        require(flags.keys == draft.flags.keys && (visibility == null) == (draft.visibility == null) && approval == draft.approval)
        require((source == null) == (draft.source == null))
        val body = JSONObject()
        if (source != draft.source) body.put(sourceKey, requireNotNull(draft.source).key)
        if (visibility != draft.visibility) body.put(visibilityKey, requireNotNull(draft.visibility).key)
        for ((key, value) in draft.flags) if (flags[key] != value) body.put(key.key, value)
        return body
    }
}

private fun Reply.listening(): ListeningPreferences? {
    if (status != 200) throw IOException()
    val row = json()
    val visibility = PlayVisibility.entries.find { it.key == row.opt(visibilityKey) }
    val flags = ListeningOption.entries.mapNotNull { option ->
        (row.opt(option.key) as? Boolean)?.let { option to it }
    }.toMap()
    val source = DiscoverySource.entries.find { it.key == row.opt(sourceKey) }
    val custom = row.opt("scrobble_to_servers") as? Boolean
    if (custom == null && source == null && visibility == null && flags.isEmpty()) return null
    val approval = (row.opt("auto_request_state") as? String)?.takeIf { it in setOf("pending", "approved", "rejected", "revoked") }
    return ListeningPreferences(visibility, flags, approval, source, custom)
}

suspend fun DroppedNeedle.Session.listeningPreferences(): ListeningPreferences? {
    val result = mutate("GET", listeningPath)
    return if (result.status in listOf(404, 405, 501)) null else result.listening()
}

suspend fun DroppedNeedle.Session.saveListeningPreferences(original: ListeningPreferences, draft: ListeningPreferences) {
    if (original == draft) return
    val body = original.patch(draft)
    if (listeningPreferences()?.copy(customScrobbling = original.customScrobbling) != original) throw AnswerChanged()
    val result = mutate("PUT", listeningPath, body)
    if (result.status in listOf(409, 412)) throw AnswerChanged()
    val saved = result.listening() ?: throw IOException()
    // Auto-request approval may change as a result of the save.
    if (saved.visibility != draft.visibility || saved.flags != draft.flags || saved.source != draft.source) throw IOException()
}

enum class PersonalMixRefresh(val message: String) {
    Started("Refreshing your personal mix in the background."),
    Running("A mix refresh is already running."),
    Unlinked("Connect ListenBrainz in DroppedNeedle to refresh your personal mix."),
    Unsupported("This server doesn’t support personal mix refresh.")
}

suspend fun DroppedNeedle.Session.refreshPersonalMix(): PersonalMixRefresh {
    val reply = mutate("POST", listOf("requests", "personal-mix", "refresh"))
    return when (reply.status) {
        400 -> PersonalMixRefresh.Unlinked
        404, 405, 501 -> PersonalMixRefresh.Unsupported
        200 -> when (reply.json().opt("status")) {
            "started" -> PersonalMixRefresh.Started
            "already_running" -> PersonalMixRefresh.Running
            else -> throw IOException()
        }
        else -> throw IOException()
    }
}
