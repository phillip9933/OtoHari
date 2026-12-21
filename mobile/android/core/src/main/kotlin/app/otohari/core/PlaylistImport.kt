package app.otohari.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.CharacterCodingException

class PlaylistFileError internal constructor(message: String) : IOException(message)

/** A one-time copy of the chosen file. Do not resolve any paths or URLs in the playlist on this device. */
class PlaylistImportFile private constructor(val filename: String, private val format: String, private val content: String) {
    val suggestedName get() = filename.substringBeforeLast('.').trim().ifBlank { "Imported playlist" }

    internal fun body(name: String, libraryOnly: Boolean): JSONObject {
        require(validName(name))
        return JSONObject().put("name", name.trim()).put("format", format).put("content", content).apply {
            if (libraryOnly) put("library_only", true)
        }
    }

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        fun validName(name: String) = name.trim().let {
            it.isNotEmpty() && it.none(Char::isISOControl) && it.toByteArray().size <= 200
        }

        fun read(filename: String, open: () -> InputStream): PlaylistImportFile {
            val format = when (filename.substringAfterLast('.', "").lowercase()) {
                "csv" -> "csv"
                "m3u", "m3u8" -> "m3u8"
                else -> throw PlaylistFileError("Choose an M3U, M3U8 or CSV file.")
            }
            return PlaylistImportFile(filename, format, readText(filename, MAX_BYTES, open))
        }

        internal fun readText(filename: String, limit: Int, open: () -> InputStream): String {
            if (filename.length > 1024 || filename.any { it.isISOControl() || it == '/' || it == '\\' })
                throw PlaylistFileError("Choose a playlist with a valid filename.")
            val data = ByteArrayOutputStream()
            open().use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    // Metadata and available() are not reliable for Android document providers.
                    val remaining = limit - data.size()
                    val count = stream.read(buffer, 0, minOf(buffer.size, remaining + 1))
                    if (count < 0) break
                    if (count == 0) throw IOException()
                    if (count > remaining) throw PlaylistFileError("Choose a file up to ${limit / 1024} KiB.")
                    data.write(buffer, 0, count)
                }
            }
            val text = try {
                data.toByteArray().decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            } catch (_: CharacterCodingException) {
                throw PlaylistFileError("Choose a UTF-8 playlist file.")
            }
            if (text.isBlank() || '\u0000' in text) throw PlaylistFileError("Choose a non-empty text playlist.")
            return text
        }
    }
}

data class UnmatchedEntry(val title: String, val artist: String, val reason: String)
data class PlaylistImportReport(val playlistId: String, val name: String, val matched: Int, val kept: Int,
                                val overLimit: Int, val unmatchedCount: Int, val unmatched: List<UnmatchedEntry>)

private fun JSONObject.count(field: String): Int {
    val value = get(field)
    require(value is Int && value >= 0)
    return value
}

suspend fun DroppedNeedle.Session.importPlaylist(file: PlaylistImportFile, name: String, libraryOnly: Boolean): PlaylistImportReport =
    withContext(Dispatchers.IO) {
        // Use the same authenticated, one-shot request path as playlist edits.
        val report = writePlaylist("POST", listOf("import"), file.body(name, libraryOnly))
        val rows = report.getJSONArray("unmatched")
        val unmatched = List(minOf(200, rows.length())) { index ->
            val entry = rows.getJSONObject(index)
            UnmatchedEntry(entry.getString("title"), entry.getString("artist"), entry.getString("reason"))
        }
        PlaylistImportReport(identifier(report.getString("playlist_id")), report.getString("name"),
            report.count("matched"), if (report.has("kept")) report.count("kept") else 0,
            report.count("over_limit"), rows.length(), unmatched)
    }
