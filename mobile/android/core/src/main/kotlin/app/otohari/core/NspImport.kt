package app.otohari.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.InputStream

/** DN translates Navidrome rules into an unsaved draft. Only the account editor may create a playlist. */
class NspImport internal constructor(row: JSONObject) {
    private val draft = if (row.isNull("draft")) null else row.getJSONObject("draft")
    val title = draft?.getString("name").orEmpty()
    val rules = draft?.let {
        require(it.keys().asSequence().all { key -> key in setOf("name", "rule_group", "sort", "order", "limit") })
        AccountRules.parse(it)
    }
    val artists = row.getJSONObject("artist_names").let { names ->
        names.keys().asSequence().associateWith { names.getString(it) }
    }
    val summary: String
    val notes: List<String>

    init {
        val kept = row.getInt("kept")
        val total = row.getInt("total")
        require(kept in 0..total && (kept > 0) == (rules != null))
        val impact = when (row.getString("direction")) {
            "exact" -> "Same matches expected."
            "wider" -> "May match more songs."
            "narrower" -> "May match fewer songs."
            else -> "Matches may differ."
        }
        summary = if (rules == null) "No usable rules." else "$kept of $total rules kept. $impact"
        val list = row.getJSONArray("notes")
        notes = List(list.length()) { index ->
            val note = list.getJSONObject(index)
            (note.getString("outcome") + " · " + note.getString("reason")).replace('_', ' ') +
                "\n" + note.getString("source").take(200)
        }
    }
}

suspend fun DroppedNeedle.Session.previewNsp(filename: String, open: () -> InputStream): NspImport? =
    withContext(Dispatchers.IO) {
        require(!offlineOnly && libraryAccess != null && filename.endsWith(".nsp", ignoreCase = true))
        val text = PlaylistImportFile.readText(filename, 65536, open)
        val body = JSONObject().put("file_name", filename).put("content", text)
        val result = mutate("POST", listOf("smart-playlists", "import"), body)
        if (result.status in setOf(404, 405, 501)) return@withContext null
        require(result.status == 200)
        NspImport(result.json())
    }
