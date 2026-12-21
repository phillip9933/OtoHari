package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

class PlaylistFile internal constructor(val filename: String, val bytes: ByteArray, val skipped: Int?) {
    companion object { const val MAX_BYTES = 64 * 1024 * 1024 }
}

enum class PlaylistFormat(val extension: String, val mime: String, val label: InterfaceLabel) {
    M3U8("m3u8", "audio/x-mpegurl", InterfaceLabel.FormatM3u8), CSV("csv", "text/csv", InterfaceLabel.FormatCsv);

    fun prefix(input: String): String = input.trim().also {
        require(it.codePointCount(0, it.length) <= 200 && it.none(Char::isISOControl))
    }

    // Use the playlist name, never a server-supplied path. Bound both UTF-8 and scalar counts.
    internal fun filename(title: String): String {
        var stem = title.replace(Regex("""[<>:"/\\|?*\p{Cc}\u202a-\u202e\u2066-\u2069]"""), "_").trim('.', ' ')
        if (Regex("""(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)""").containsMatchIn(stem)) stem = "_$stem"
        val name = StringBuilder()
        var size = 0
        var index = 0
        for (count in 0 until 120) {
            if (index >= stem.length) break
            val c = stem.codePointAt(index)
            size += when { c < 128 -> 1; c < 2048 -> 2; c < 65536 -> 3; else -> 4 }
            if (size > 220) break
            name.appendCodePoint(c)
            index += Character.charCount(c)
        }
        return name.toString().trimEnd('.', ' ').ifEmpty { "playlist" } + "." + extension
    }

    internal fun file(title: String, reply: Reply): PlaylistFile {
        require(reply.status == 200 && reply.type.substringBefore(';').trim().equals(mime, ignoreCase = true))
        require(reply.bytes.size in 1..PlaylistFile.MAX_BYTES)
        val start = reply.bytes.decodeToString(0, minOf(reply.bytes.size, 256)).trimStart { it.isWhitespace() || it == '\uFEFF' }
        require(start.isNotEmpty() && !start.startsWith('<'))
        return PlaylistFile(filename(title), reply.bytes, reply.skippedTracks)
    }
}

fun AppLanguage.playlistExportReceipt(filename: String, skipped: Int?): String {
    val template = when (skipped) {
        null -> this[InterfaceLabel.ExportSavedUnknown]
        0 -> this[InterfaceLabel.ExportSavedAll]
        1 -> this[InterfaceLabel.ExportSavedOneSkipped]
        else -> this[InterfaceLabel.ExportSavedSkipped].replace("{count}", skipped.toString())
    }
    return template.replace("{file}", filename)
}

// Only expand placeholders in the original translation. Either name can contain literal braces.
fun AppLanguage.playlistInvitation(listener: String, title: String): String =
    this[InterfaceLabel.AddListenerDetail].split("{listener}").joinToString(listener) { it.replace("{title}", title) }

data class PlaylistListener(val id: String, val name: String, val editor: Boolean)
class PlaylistSharing internal constructor(
    internal val scope: Any, internal val id: String, val everyone: Boolean,
    val members: List<PlaylistListener>, val directory: List<PlaylistListener>
) {
    fun matches(query: String): List<PlaylistListener> {
        val term = query.trim().ifEmpty { return emptyList() }
        val existing = members.mapTo(hashSetOf()) { it.id }
        return directory.asSequence().filter { it.id !in existing && it.name.contains(term, ignoreCase = true) }.take(8).toList()
    }
}

private fun JSONObject.audience(id: String): Boolean {
    if (opt("id") != id || opt("is_owner") != true || opt("is_redacted") != false) throw PlaylistChanged()
    return opt("is_public") as? Boolean ?: throw PlaylistChanged()
}

private fun JSONObject.people(): List<PlaylistListener> {
    val rows = getJSONArray("members")
    val ids = hashSetOf<String>()
    return List(rows.length()) { i ->
        val row = rows.getJSONObject(i)
        val id = identifier(row.get("user_id") as String)
        require(ids.add(id))
        PlaylistListener(id, row.get("display_name") as String, row.get("can_edit") as Boolean)
    }
}

private fun List<PlaylistListener>.rights() = associate { it.id to it.editor }

private suspend fun DroppedNeedle.Session.playlistListeners(id: String) =
    mutate("GET", listOf("playlists", id, "members")).also { require(it.status == 200) }.json().people()

// Who keeps access after either change depends on both visibility and the full member list.
private suspend fun DroppedNeedle.Session.checkPlaylistSharing(before: PlaylistSharing) {
    if (read("playlists", before.id).audience(before.id) != before.everyone) throw PlaylistChanged()
    if (playlistListeners(before.id).rights() != before.members.rights()) throw PlaylistChanged()
}

suspend fun DroppedNeedle.Session.playlistSharing(pin: Pin): PlaylistSharing {
    require(pin.kind == Kind.Playlist)
    val id = identifier(pin.id)
    val everyone = read("playlists", id).audience(id)
    val members = playlistListeners(id)
    val me = identifier(read("me").get("id") as String)
    val directory = listenerDirectory().filterNot { it.id == me }.map { PlaylistListener(it.id, it.name, false) }
    require(directory.rights().size == directory.size)
    return PlaylistSharing(sessionScope, id, everyone, members, directory)
}

// Visibility and membership use separate DN writes. Never resend an unchanged list.
suspend fun DroppedNeedle.Session.setPlaylistVisibility(before: PlaylistSharing, everyone: Boolean): PlaylistSharing {
    require(before.scope === sessionScope && before.everyone != everyone)
    checkPlaylistSharing(before)
    val reply = writePlaylist("PATCH", listOf(before.id, "visibility"), JSONObject().put("is_public", everyone))
    if (reply.audience(before.id) != everyone) throw PlaylistChanged()
    return PlaylistSharing(sessionScope, before.id, everyone, before.members, before.directory)
}

suspend fun DroppedNeedle.Session.setPlaylistListeners(before: PlaylistSharing, next: List<PlaylistListener>): PlaylistSharing {
    require(before.scope === sessionScope)
    val rights = next.rights()
    val known = (before.members + before.directory).mapTo(hashSetOf()) { it.id }
    require(rights.size == next.size && known.containsAll(rights.keys) && rights != before.members.rights())
    val path = listOf(before.id, "members")
    checkPlaylistSharing(before)
    val body = JSONObject().put("user_ids", JSONArray(rights.keys.toList()))
        .put("editor_ids", JSONArray(rights.filterValues { it }.keys.toList()))
    val result = writePlaylist("PUT", path, body).people()
    if (result.rights() != rights) throw PlaylistChanged()
    return PlaylistSharing(sessionScope, before.id, before.everyone, result, before.directory)
}

suspend fun DroppedNeedle.Session.leavePlaylist(pin: Pin) {
    require(pin.kind == Kind.Playlist)
    val item = read("playlists", pin.id)
    if (item.opt("id") != pin.id || item.opt("is_owner") != false || item.opt("is_public") != false ||
        item.opt("can_delete") != false || item.opt("is_redacted") != false) throw PlaylistChanged()
    val receipt = writePlaylist("DELETE", listOf(pin.id, "members", "me"))
    require(receipt.opt("status") == "ok")
}
