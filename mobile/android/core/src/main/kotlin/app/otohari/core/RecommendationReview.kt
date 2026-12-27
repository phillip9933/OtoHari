package app.otohari.core

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.IOException

internal enum class RecommendationOrigin(val wire: String) { TopPicks("top_picks"), Deck("deck") }

class Recommendation internal constructor(
    internal val origin: RecommendationOrigin, internal val group: String, internal val artistId: String?,
    val title: String, val artist: String
) {
    val coverTile: String get() = "group:$group"
}

class RecommendationReview internal constructor(internal val pick: Recommendation, ledger: DiscoverLedger) {
    val legacy = ledger.legacy
    val previous = ledger.items.filter {
        it.target == "album" && it.id == pick.group || it.target == "artist" && it.id == pick.artistId
    }
    val actions = when {
        previous.isNotEmpty() -> emptyList()
        legacy -> if (pick.artistId != null) listOf(PickAction.Pass) else emptyList()
        else -> PickAction.entries.filter { it != PickAction.Request && (it != PickAction.Artist || pick.artistId != null) }
    }
}

// A cached deck can still contain a pick dismissed from another client.
// Opening a normal chart, station or weekly exploration never reads the feedback ledger.
suspend fun DroppedNeedle.Session.guidePage(guide: DiscoverGuide): ExplorePage {
    if (guide.items.none { it.recommendation != null }) return guide.previewPage()
    val answers = try { feedbackLedger(true).items }
        catch (e: CancellationException) { throw e }
        catch (e: SessionExpired) { throw e }
        catch (_: Exception) {
            return ExplorePage(guide.items, null, listOf(guide.notice, "Couldn’t check previous answers. Some picks may reappear.")
                .filter(String::isNotEmpty).joinToString(" · "))
        }
    val hidden = answers.mapTo(hashSetOf()) { it.target to it.id }
    val visible = guide.items.filter { row ->
        val pick = row.recommendation ?: return@filter true
        ("album" to pick.group) !in hidden && (pick.artistId == null || ("artist" to pick.artistId) !in hidden)
    }
    return ExplorePage(visible, null, guide.notice)
}

suspend fun DroppedNeedle.Session.reviewRecommendation(pick: Recommendation) =
    RecommendationReview(pick, feedbackLedger(true))

suspend fun DroppedNeedle.Session.answerRecommendation(review: RecommendationReview, action: PickAction): String {
    require(action in review.actions)
    val pick = review.pick
    val ledger = feedbackLedger(true)
    if (review.legacy != ledger.legacy || action !in RecommendationReview(pick, ledger).actions) throw AnswerChanged()
    if (!ledger.legacy)
        return saveFeedback(pick.group, pick.artistId, pick.artist, pick.title, pick.origin.wire, action, ledger.items)
    val body = JSONObject().put("release_group_mbid", pick.group).put("artist_mbid", requireNotNull(pick.artistId))
        .put("release_name", pick.title).put("artist_name", pick.artist)
    val reply = mutate("POST", listOf("discover", "queue", "ignore"), body)
    if (reply.status != 204) throw IOException()
    return "Album hidden"
}
