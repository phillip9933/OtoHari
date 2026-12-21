package app.otohari.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.IOException

enum class DeckRefresh(private val message: InterfaceLabel) {
    Ready(InterfaceLabel.DeckReady), Building(InterfaceLabel.DeckBuilding),
    Disabled(InterfaceLabel.DeckDisabled), Failed(InterfaceLabel.DeckFailed);

    val label get() = label(AppLanguage.en)
    fun label(language: AppLanguage) = language[message]
}

// DN 3.0–3.1 only. A force request replaces the listener’s deck across clients.
// Reuse a newer deck or join an active build. Only the explicit confirmation can POST.
suspend fun DroppedNeedle.Session.refreshDeck(guide: DiscoverGuide): DeckRefresh =
    refreshDeck(guide) { delay(4_000) }

internal suspend fun DroppedNeedle.Session.refreshDeck(guide: DiscoverGuide, pause: suspend () -> Unit): DeckRefresh {
    require(guide.canRefreshDeck)
    suspend fun status() = read("discover/queue/status")
    fun changed(row: JSONObject): Boolean {
        val id = row.get("queue_id") as String
        require(id.isNotBlank())
        return id != guide.deckId
    }
    var row = status()
    when (row.getString("status")) {
        "ready" -> if (changed(row)) return DeckRefresh.Ready
        "building", "idle", "error" -> Unit
        else -> throw IOException()
    }
    if (row.getString("status") != "building") {
        val reply = mutate("POST", listOf("discover", "queue", "generate"), JSONObject().put("force", true))
        if (reply.status != 200) throw IOException()
        row = reply.json()
        when (row.getString("action")) {
            "disabled" -> return DeckRefresh.Disabled
            "started", "already_building", "already_ready" -> Unit
            else -> throw IOException()
        }
    }
    for (attempt in 1..12) {
        if (row.getString("status") != "building") break
        pause()
        currentCoroutineContext().ensureActive()
        row = status()
    }
    return when (row.getString("status")) {
        "ready" -> if (changed(row)) DeckRefresh.Ready else DeckRefresh.Failed
        "building" -> DeckRefresh.Building
        "error" -> DeckRefresh.Failed
        else -> throw IOException()
    }
}
