package app.otohari.core

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.IOException

enum class ImportStage(val wire: String?, val title: InterfaceLabel) {
    None(null, InterfaceLabel.HistoryNoImport), Pending("pending", InterfaceLabel.HistoryWaiting),
    Exporting("exporting", InterfaceLabel.HistoryExporting),
    Importing("importing", InterfaceLabel.HistoryImporting), Current("current", InterfaceLabel.HistoryCurrent),
    Failed("failed", InterfaceLabel.HistoryFailed), Forgotten("forgotten", InterfaceLabel.HistoryPaused);

    val active get() = this == Pending || this == Exporting || this == Importing
}

@ConsistentCopyVisibility
data class DiscoverHistory internal constructor(
    val stage: ImportStage, val plays: Long, val importedListens: Long, val account: String?,
    val lastSyncedAt: Long?, val source: String?, val oldestListenedAt: Long?, val newestListenedAt: Long?
)

@ConsistentCopyVisibility
data class HistoryStatus internal constructor(val history: DiscoverHistory, val canImport: Boolean)
class HistoryConsentRequired : IOException()

private val historyPath = listOf("me", "listening-history")
private val unsupportedHistory = setOf(404, 405, 501)
private fun JSONObject.historyNumber(key: String): Long? {
    if (isNull(key)) return null
    val value = get(key)
    require(value is Int || value is Long)
    return (value as Number).toLong().also { require(it >= 0) }
}

private fun Reply.history(): DiscoverHistory {
    val row = json()
    fun text(key: String) = if (row.isNull(key)) null else row.get(key) as String
    require(row.has("state"))
    val stage = ImportStage.entries.single { it.wire == text("state") }
    val source = text("source")
    require(source == null || source in setOf("upload", "export"))
    return DiscoverHistory(stage, requireNotNull(row.historyNumber("plays")), requireNotNull(row.historyNumber("imported_listens")),
        text("account"), row.historyNumber("last_synced_at"), source, row.historyNumber("oldest_listened_at"),
        row.historyNumber("newest_listened_at"))
}

// DN 3.2 can start a first export on GET. Never probe that route on an
// unknown or prerelease version without a separate, explicit acknowledgement.
internal fun supportsHistoryOptIn(version: String): Boolean {
    val match = Regex("""v?([0-9]+)\.([0-9]+)\.[0-9]+(?:\+[A-Za-z0-9_.-]+)?""").matchEntire(version) ?: return false
    val major = match.groupValues[1].toIntOrNull() ?: return false
    val minor = match.groupValues[2].toIntOrNull() ?: return false
    return major > 3 || major == 3 && minor >= 3
}

private suspend fun DroppedNeedle.Session.historyFlag(path: List<String>, check: (JSONObject) -> Boolean): Boolean {
    return try {
        val reply = mutate("GET", path)
        reply.status == 200 && check(reply.json())
    } catch (e: CancellationException) { throw e }
      catch (e: SessionExpired) { throw e }
      catch (_: Exception) { false }
}

private suspend fun DroppedNeedle.Session.supportsOptIn() =
    historyFlag(listOf("version")) { supportsHistoryOptIn(it.optString("version")) }

private suspend fun DroppedNeedle.Session.importEnabled() =
    historyFlag(listOf("home", "integration-status")) { it.opt("listenbrainz") == true }

private suspend fun DroppedNeedle.Session.historySnapshot(): DiscoverHistory? {
    val reply = mutate("GET", historyPath)
    if (reply.status in unsupportedHistory) return null
    if (reply.status != 200) throw IOException()
    return reply.history()
}

// Keep only the stage on Discover. Never expose the linked account or play counts there.
// A completed or failed import is relevant only while following it on this visit.
suspend fun DroppedNeedle.Session.discoverImportStage(following: Boolean): ImportStage? {
    if (!supportsOptIn() || !importEnabled()) return null
    return when (val stage = historySnapshot()?.stage) {
        null, ImportStage.Forgotten -> null
        ImportStage.Current, ImportStage.Failed -> stage.takeIf { following }
        else -> stage
    }
}

suspend fun DroppedNeedle.Session.offerHistoryImport(): Boolean = discoverImportStage(false) == ImportStage.None

suspend fun DroppedNeedle.Session.discoverHistory(allowLegacy: Boolean = false): HistoryStatus? {
    val optIn = supportsOptIn()
    if (!optIn && !allowLegacy) throw HistoryConsentRequired()
    val snapshot = historySnapshot() ?: return null
    val eligible = when (snapshot.stage) {
        ImportStage.None -> optIn
        ImportStage.Failed, ImportStage.Forgotten -> true
        else -> false
    }
    return HistoryStatus(snapshot, eligible && importEnabled())
}

suspend fun DroppedNeedle.Session.startHistoryImport(original: HistoryStatus, allowLegacy: Boolean = false): HistoryStatus {
    if (!original.canImport || discoverHistory(allowLegacy) != original) throw AnswerChanged()
    val reply = mutate("POST", historyPath + "import")
    if (reply.status in setOf(409, 412)) throw AnswerChanged()
    if (reply.status != 202) throw IOException()
    val started = reply.history()
    if (!started.stage.active && started.stage != ImportStage.Current) throw IOException()
    return HistoryStatus(started, false)
}

suspend fun DroppedNeedle.Session.forgetDiscoverHistory(original: HistoryStatus, allowLegacy: Boolean = false): HistoryStatus {
    if (discoverHistory(allowLegacy)?.history != original.history) throw AnswerChanged()
    val reply = observations.forget { mutate("DELETE", listOf("discover", "history")) }
    if (reply.status in setOf(409, 412)) throw AnswerChanged()
    if (reply.status != 204) throw IOException()
    val result = discoverHistory(allowLegacy) ?: throw IOException()
    if (result.history.stage != ImportStage.Forgotten || result.history.importedListens != 0L) throw IOException()
    return result
}
