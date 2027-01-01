package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

data class PlaylistFolder(val id: String, val name: String, val parentId: String?, val order: Long?)
data class PlaylistPlacement(val playlistId: String, val folderId: String?, val order: Long?)
data class FolderRow(val folder: PlaylistFolder, val depth: Int)

/** One listener's DN organization. Folder and playlist IDs live in separate namespaces. */
class PlaylistFolders private constructor(
    internal val owner: Any,
    val folders: List<PlaylistFolder>,
    val placements: List<PlaylistPlacement>,
) {
    private val indexed = folders.associateBy { it.id }
    private val byPlaylist = placements.associateBy { it.playlistId }
    val tree: List<FolderRow>

    init {
        require(indexed.size == folders.size && byPlaylist.size == placements.size)
        require(placements.all { it.folderId == null || it.folderId in indexed })
        // DN returns siblings in sort_order, name, id order. An iterative traversal
        // preserves that order even if a child precedes its parent in the flat list.
        val children = folders.groupBy { it.parentId }
        tree = buildList {
            val pending = ArrayDeque<FolderRow>()
            fun push(parent: String?, depth: Int) {
                for (f in children[parent].orEmpty().asReversed()) pending.addLast(FolderRow(f, depth))
            }
            push(null, 0)
            while (pending.isNotEmpty()) {
                val row = pending.removeLast()
                add(row)
                push(row.folder.id, row.depth + 1)
            }
        }
        require(tree.size == folders.size) // orphan or cycle
    }

    operator fun get(id: String?) = indexed[id]
    fun folderFor(pin: Pin): String? = if (pin.kind == Kind.Playlist) byPlaylist[pin.id]?.folderId else null

    /** null here is Unfiled. All playlists bypasses scope entirely, retaining smart and local lists. */
    fun scoped(picks: List<Pick>, folderId: String?): List<Pick> {
        val regular = picks.filter { it.pin.kind == Kind.Playlist }
        if (folderId == null) return regular.filter { folderFor(it.pin) == null }
        require(folderId in indexed)
        val readable = regular.associateBy { it.pin.id }
        return placements.mapNotNull { if (it.folderId == folderId) readable[it.playlistId] else null }
    }

    fun path(id: String): List<PlaylistFolder> {
        val path = mutableListOf<PlaylistFolder>()
        var folder = indexed.getValue(id)
        while (true) {
            path.add(folder)
            folder = indexed[folder.parentId] ?: return path.asReversed()
        }
    }

    fun destinations(moving: String?): List<FolderRow> {
        if (moving == null) return tree
        val excluded = hashSetOf(moving)
        return tree.filter { row ->
            if (row.folder.parentId in excluded) excluded.add(row.folder.id)
            row.folder.id !in excluded
        }
    }

    internal fun sameAs(other: PlaylistFolders) = owner === other.owner &&
        folders == other.folders && placements == other.placements

    companion object {
        fun validName(input: String): Boolean {
            val name = input.trim()
            return name.codePointCount(0, name.length) in 1..200 && name.none(Char::isISOControl)
        }

        internal fun parse(owner: Any, data: JSONObject): PlaylistFolders {
            fun JSONObject.id(field: String) = identifier(get(field) as String).also { require(it.none(Char::isISOControl)) }
            fun JSONObject.optionalId(field: String) = if (isNull(field)) null else id(field)
            fun JSONObject.order() = if (isNull("sort_order")) null else when (val n = get("sort_order")) {
                is Int -> n.toLong()
                is Long -> n
                else -> error("Invalid order")
            }
            val folders = data.getJSONArray("folders")
            val placements = data.getJSONArray("placements")
            return PlaylistFolders(owner,
                List(folders.length()) { index ->
                    with(folders.getJSONObject(index)) {
                        PlaylistFolder(id("id"), (get("name") as String).also { require(it.isNotBlank()) },
                            optionalId("parent_id"), order())
                    }
                },
                List(placements.length()) { index ->
                    with(placements.getJSONObject(index)) {
                        PlaylistPlacement(id("playlist_id"), optionalId("folder_id"), order())
                    }
                })
        }
    }
}

sealed interface PlaylistFolderChange {
    data class Create(val name: String, val parentId: String?) : PlaylistFolderChange
    data class Rename(val id: String, val name: String) : PlaylistFolderChange
    data class Move(val id: String, val parentId: String?) : PlaylistFolderChange
    data class Delete(val id: String) : PlaylistFolderChange
    data class File(val playlist: Pin, val folderId: String?) : PlaylistFolderChange
}

class PlaylistFoldersUnavailable : IOException()
class PlaylistFoldersChanged(val latest: PlaylistFolders?) : IOException()

private const val foldersRoute = "playlist-folders"

private suspend fun DroppedNeedle.Session.decodeFolders(reply: Reply): PlaylistFolders {
    if (reply.status != 200) throw IOException()
    return withContext(Dispatchers.Default) { PlaylistFolders.parse(sessionScope, reply.json()) }
}

suspend fun DroppedNeedle.Session.playlistFolders(): PlaylistFolders {
    val reply = mutate("GET", listOf(foldersRoute))
    if (reply.status == 404 || reply.status == 405) throw PlaylistFoldersUnavailable()
    return decodeFolders(reply)
}

suspend fun DroppedNeedle.Session.changePlaylistFolders(
    before: PlaylistFolders, change: PlaylistFolderChange
): PlaylistFolders {
    require(before.owner === sessionScope)
    fun name(input: String) = input.trim().also { require(PlaylistFolders.validName(it)) }
    fun folder(id: String) = requireNotNull(before[id])
    fun destination(id: String?): Any = if (id == null) JSONObject.NULL else folder(id).id
    suspend fun send(method: String, route: List<String>, body: JSONObject? = null): PlaylistFolders {
        // The API has no conditional revision. Refuse to overwrite a change we can
        // already see and never retry a write with an uncertain outcome.
        val latest = playlistFolders()
        if (!latest.sameAs(before)) throw PlaylistFoldersChanged(latest)
        coroutineContext.ensureActive()
        val reply = mutate(method, route, body)
        if (reply.status in listOf(404, 409, 412)) throw PlaylistFoldersChanged(null)
        return decodeFolders(reply)
    }
    return when (change) {
        is PlaylistFolderChange.Create -> send("POST", listOf(foldersRoute),
            JSONObject().put("name", name(change.name)).put("parent_id", destination(change.parentId)))
        is PlaylistFolderChange.Rename -> send("PATCH", listOf(foldersRoute, folder(change.id).id),
            JSONObject().put("name", name(change.name)))
        is PlaylistFolderChange.Move -> {
            require(change.parentId == null || before.path(change.parentId).none { it.id == change.id })
            send("PATCH", listOf(foldersRoute, folder(change.id).id),
                JSONObject().put("parent_id", destination(change.parentId)))
        }
        is PlaylistFolderChange.Delete -> send("DELETE", listOf(foldersRoute, folder(change.id).id))
        is PlaylistFolderChange.File -> {
            require(change.playlist.kind == Kind.Playlist && change.playlist.id.none(Char::isISOControl))
            send("PUT", listOf("playlists", identifier(change.playlist.id), "folder"),
                JSONObject().put("folder_id", destination(change.folderId)))
        }
    }
}
