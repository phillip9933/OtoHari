package app.otohari.core

import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.coroutineContext

private suspend fun DroppedNeedle.Session.adminIdentity(): String? {
    check(!offlineOnly)
    val me = read("me")
    check(!offlineOnly)
    if (me.opt("role") != "admin") return null
    return (me.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: throw IOException()
}

suspend fun DroppedNeedle.Session.isServerAdmin() = adminIdentity() != null
internal suspend fun DroppedNeedle.Session.requireServerAdmin(): String = adminIdentity() ?: throw IOException()

data class ServerDiagnostics(
    val queues: List<Queue>, val jobs: List<Job>, val calls: List<Calls>, val limiters: List<Limiter>
) {
    data class Queue(val kind: String, val queued: Long, val running: Long, val failed: Long)
    data class Job(val name: String, val state: String, val heartbeatMs: Long?, val error: String?)
    data class Calls(val source: String, val priority: String, val outcome: String, val calls: Long, val lastMinute: Long)
    data class Limiter(val source: String, val perSecond: Double, val remaining: Long, val burst: Long)
}

private fun JSONObject.label(field: String) = (get(field) as String).also { require(it.isNotBlank()) }
private fun JSONObject.countOf(field: String): Long {
    val count = get(field)
    require(count is Long || count is Int)
    return (count as Number).toLong().also { require(it >= 0) }
}
private fun <T> JSONObject.records(field: String, map: (JSONObject) -> T): List<T> {
    val rows = getJSONArray(field)
    return List(rows.length()) { map(rows.getJSONObject(it)) }
}

suspend fun DroppedNeedle.Session.serverDiagnostics(): ServerDiagnostics {
    requireServerAdmin()
    val work = read("admin/queue-stats")
    val providers = read("admin/provider-stats")
    return ServerDiagnostics(
        work.records("queues") {
            ServerDiagnostics.Queue(it.label("kind"), it.countOf("queued"), it.countOf("running"), it.countOf("failed"))
        },
        work.records("jobs") {
            ServerDiagnostics.Job(it.label("name"), it.label("state"),
                if (it.isNull("last_heartbeat_at")) null else it.countOf("last_heartbeat_at"),
                it.opt("last_error") as? String)
        },
        providers.records("calls") {
            ServerDiagnostics.Calls(it.label("source"), it.label("priority"), it.label("outcome"),
                it.countOf("calls"), it.countOf("calls_last_minute"))
        },
        providers.records("limiters") {
            val rate = (it.get("per_second") as Number).toDouble()
            require(rate.isFinite() && rate >= 0)
            ServerDiagnostics.Limiter(it.label("source"), rate, it.countOf("remaining"), it.countOf("burst"))
        }
    )
}

data class LibraryRun(val kind: String, val state: String, val queuedSeconds: Long)
class LibraryScans internal constructor(
    internal val scope: Any, internal val admin: String, internal val revision: String?,
    val enabled: Boolean, val stats: LibraryStatistics, val active: LibraryRun?, val queued: LibraryRun?,
    val recent: List<LibraryRun>
) {
    val canScan get() = enabled && !revision.isNullOrBlank()
    val busy get() = active != null || queued != null
}

private fun runInfo(row: JSONObject) = LibraryRun(row.label("kind"), row.label("state"), row.countOf("queued_at"))
private fun JSONObject.runOrNull(field: String): LibraryRun? = when (val value = get(field)) {
    JSONObject.NULL -> null
    else -> runInfo(value as JSONObject)
}

suspend fun DroppedNeedle.Session.libraryScans(): LibraryScans {
    val admin = requireServerAdmin()
    val policy = read("settings/library")
    val stats = libraryStatistics()
    val runs = read("library/scan/runs/current")
    val history = read("library/scan/runs/history", params = mapOf("limit" to "5"))
    return LibraryScans(sessionScope, admin, policy.opt("policy_revision") as? String,
        policy.get("enabled") as Boolean, stats, runs.runOrNull("active"), runs.runOrNull("queued"),
        history.records("items", ::runInfo).take(5))
}

enum class ScanResult(val message: String) {
    Started("Scan started."), Queued("Scan queued."), Coalesced("An existing scan already covers these files."),
    Expanded("The queued scan now includes these files."), Conflict("Another scan is using the worker."),
    Changed("The library settings changed or scanning was disabled. Review the refreshed status before trying again.")
}

suspend fun DroppedNeedle.Session.startLibraryScan(reviewed: LibraryScans): ScanResult {
    check(reviewed.canScan && sessionScope === reviewed.scope && requireServerAdmin() == reviewed.admin)
    val body = JSONObject().put("kind", "incremental").put("scope_ids", JSONArray())
        .put("expected_policy_revision", reviewed.revision)
    coroutineContext.ensureActive()
    check(!offlineOnly)
    val answer = mutate("POST", listOf("library", "scan", "runs"), body)
    if (answer.status == 409) return ScanResult.Changed
    if (answer.status != 202) throw IOException()
    val disposition = answer.json().label("disposition")
    return ScanResult.entries.firstOrNull { it != ScanResult.Changed && it.name.lowercase() == disposition } ?: throw IOException()
}
