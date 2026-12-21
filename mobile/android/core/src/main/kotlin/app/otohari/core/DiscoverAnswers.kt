package app.otohari.core

import org.json.JSONObject
import java.io.IOException

enum class PickAction(val code: String, val title: InterfaceLabel) {
    Request("request", InterfaceLabel.PickRequest),
    Known("know_it", InterfaceLabel.PickKnowIt),
    NotNow("not_now", InterfaceLabel.PickNotNow),
    Artist("not_artist", InterfaceLabel.PickNotArtist),
    Pass("no", InterfaceLabel.PickPass);

    val label get() = AppLanguage.en[title]
}

private val WeeklyTab.origin get() = when (this) {
    WeeklyTab.Week -> "weekly_set"
    WeeklyTab.Further -> "dig_further"
    WeeklyTab.Later -> "later"
    WeeklyTab.Past, WeeklyTab.Kept -> null
}

fun WeeklyAlbum.actions(tab: WeeklyTab): List<PickAction> {
    if (tab.origin == null || group == null) return emptyList()
    return PickAction.entries.filter {
        when (it) {
            PickAction.Request -> requestable && local == null && state in setOf("open", "later")
            PickAction.Artist -> artistId != null
            else -> true
        }
    }
}

class AnswerChanged : IOException()
class DiscoverAnswer internal constructor(val target: String, val id: String, val kind: String, val artist: String,
                                          val album: String, private val timestamp: Long,
                                          val group: String, private val artistId: String, private val expires: Long?,
                                          internal val legacy: Boolean = false) {
    val title get() = (if (target == "artist") artist else album).ifBlank { id }
    val label get() = label(AppLanguage.en)
    fun label(language: AppLanguage) = PickAction.entries.firstOrNull { target in setOf("album", "artist") && it.code == kind && it != PickAction.Request }?.let { language[it.title] }
    internal fun matches(other: DiscoverAnswer) = target == other.target && id == other.id
    internal fun unchanged(other: DiscoverAnswer) = matches(other) && legacy == other.legacy && timestamp == other.timestamp &&
        kind == other.kind && artist == other.artist && album == other.album &&
        group == other.group && artistId == other.artistId && expires == other.expires
}

private fun JSONObject.answer(): DiscoverAnswer {
    val target = getString("target")
    val id = requireNotNull(mbid("target_mbid"))
    return DiscoverAnswer(target, id, getString("kind"), getString("artist_name"), getString("release_name"), getLong("created_at"),
        getString("release_group_mbid"), getString("artist_mbid"), if (isNull("expires_at")) null else getLong("expires_at"))
}

internal class DiscoverLedger(val items: List<DiscoverAnswer>, val legacy: Boolean)

// Only an unsupported read can select the older API. Never retry a write against another route.
internal suspend fun DroppedNeedle.Session.feedbackLedger(allowLegacy: Boolean): DiscoverLedger {
    val reply = mutate("GET", listOf("discover", "feedback"))
    if (reply.status == 200) {
        val rows = reply.json().getJSONArray("items")
        return DiscoverLedger(List(rows.length()) { rows.getJSONObject(it).answer() }, false)
    }
    if (!allowLegacy || reply.status !in setOf(404, 405)) throw IOException()
    val rows = read("discover/queue/ignored").getJSONArray("items")
    return DiscoverLedger(List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        val group = requireNotNull(row.mbid("release_group_mbid"))
        DiscoverAnswer("album", group, "no", row.get("artist_name") as String, row.get("release_name") as String,
            row.getLong("ignored_at"), group, row.get("artist_mbid") as String, null, legacy = true)
    }, true)
}

suspend fun DroppedNeedle.Session.discoverAnswers(): List<DiscoverAnswer> = feedbackLedger(false).items

suspend fun DroppedNeedle.Session.undoAnswer(answer: DiscoverAnswer) {
    require(answer.target in setOf("album", "artist") && answer.label != null && answer.id.matches(mbid))
    val latest = feedbackLedger(answer.legacy).items.singleOrNull { it.matches(answer) }
    if (latest == null || !answer.unchanged(latest)) throw AnswerChanged()
    val path = if (answer.legacy) listOf("discover", "queue", "ignored", answer.id)
        else listOf("discover", "feedback", answer.target, answer.id)
    val reply = mutate("DELETE", path)
    if (reply.status != 204) throw IOException()
}

/** Newer answers replace existing ones in DN. Reject a silent overwrite, including unknown kinds. */
suspend fun DroppedNeedle.Session.decide(album: WeeklyAlbum, tab: WeeklyTab, action: PickAction): String {
    require(action in album.actions(tab))
    val group = checkedGroup(album)
    val body = JSONObject().put("made_from", tab.origin).put("artist_mbid", album.artistId)
    if (action == PickAction.Request) {
        body.put("musicbrainz_id", group).put("artist", album.artist).put("album", album.title)
        return submitAlbum(group, body)
    }
    return saveFeedback(group, album.artistId, album.artist, album.title, requireNotNull(tab.origin), action, discoverAnswers())
}

internal suspend fun DroppedNeedle.Session.saveFeedback(group: String, artistId: String?, artist: String, title: String,
                                                         origin: String, action: PickAction, existing: List<DiscoverAnswer>): String {
    val body = JSONObject().put("made_from", origin).put("artist_mbid", artistId)
    val target = if (action == PickAction.Artist) "artist" else "album"
    val id = if (target == "artist") requireNotNull(artistId) else group
    if (existing.any { it.target == target && it.id == id }) throw AnswerChanged()
    body.put("release_group_mbid", group).put("artist_name", artist).put("release_name", title)
        .put("kind", action.code)
    val reply = mutate("POST", listOf("discover", "feedback"), body)
    if (reply.status != 200) throw IOException()
    val result = reply.json().answer()
    require(result.id == id && result.target == target && result.kind == action.code)
    return "Answer saved"
}

suspend fun DroppedNeedle.Session.requestAlbum(item: CatalogItem, edition: AlbumEdition?): String {
    val group = requireNotNull(item.group)
    require(group.matches(mbid) && item.kind == CatalogKind.Album && item.requestable && !item.requested &&
        item.artist.isNotBlank() && item.title.isNotBlank())
    if (edition != null) {
        val current = albumEditions(item)
        require(current.none { it.owned } && edition in current)
    }
    return submitAlbum(group, JSONObject().put("musicbrainz_id", group).put("artist", item.artist)
        .put("album", item.title).put("release_mbid", edition?.release))
}

private suspend fun DroppedNeedle.Session.submitAlbum(group: String, body: JSONObject): String {
    val reply = mutate("POST", listOf("requests", "albums"), body)
    if (reply.status != 202) throw IOException()
    val result = reply.json()
    require(result.opt("success") == true && result.mbid("musicbrainz_id") == group)
    return when (result.getString("status")) {
        "awaiting_approval" -> "Awaiting approval"
        "imported" -> requestReceipt(result.place(), "Imported")
        "queued", "pending", "downloading" -> "Requested"
        else -> throw IOException()
    }
}
