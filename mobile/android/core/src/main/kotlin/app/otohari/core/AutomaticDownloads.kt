package app.otohari.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

enum class CollectionKind(val label: String) {
    Recent("Recently added"), Favorites("Favorites"), Artist("Artist"), Album("Album"),
    Playlist("Playlist"), Smart("DN smart playlist"), Device("Device smart playlist"), Filter("Filtered section")
}

data class DownloadCollection(val kind: CollectionKind, val id: String = "", val name: String = kind.label,
                              val importedFilter: FilteredSection? = null) {
    val key get() = kind.name + ":" + id
    val top get() = kind == CollectionKind.Recent || kind == CollectionKind.Favorites
    init {
        if (importedFilter != null) require(kind == CollectionKind.Filter && id == importedFilter.id && importedFilter.valid)
        if (top) require(id.isEmpty()) else identifier(id)
        require(name.isNotBlank() && name.length <= 4096)
    }

    companion object {
        fun from(section: FilteredSection): DownloadCollection {
            require(section.valid)
            return DownloadCollection(CollectionKind.Filter, section.id, section.name)
        }

        fun from(pin: Pin) = when (pin.kind) {
            Kind.Artist -> CollectionKind.Artist
            Kind.Album -> CollectionKind.Album
            Kind.Playlist -> CollectionKind.Playlist
            Kind.Smart -> CollectionKind.Smart
            Kind.LocalSmart -> CollectionKind.Device
            else -> null
        }?.let { runCatching { DownloadCollection(it, pin.id, pin.title) }.getOrNull() }
    }
}

data class DownloadPolicy(val sources: List<DownloadCollection> = emptyList(), val limitMiB: Int = 512,
                          val unmetered: Boolean = true, val waveforms: Boolean = false,
                          val background: Boolean = false, val quality: StreamQuality = StreamQuality(),
                          val cachePlayback: Boolean = false, val cacheMiB: Int = 512,
                          val aheadWifi: ReadAhead = ReadAhead(), val aheadCellular: ReadAhead = ReadAhead(),
                          val completeDownloads: Boolean = true) {
    val readsAhead get() = aheadWifi.count > 0 || aheadCellular.count > 0
    fun ahead(cellular: Boolean) = if (cellular) aheadCellular else aheadWifi
    val scheduled get() = background && sources.isNotEmpty()
    val bytes get() = limitMiB * 1048576L
    val cacheBytes get() = cacheMiB * 1048576L
    init {
        require(sources.size <= 32 && sources.distinctBy { it.key }.size == sources.size && limitMiB in limits && cacheMiB in limits)
    }
    companion object { val limits = listOf(128, 256, 512, 1024, 2048, 4096) }
}

// Positions refer to this filter’s unique membership list. A song may belong to several contributors.
data class DownloadGroup(val parent: DownloadCollection, val positions: List<Int>)

// Stored alongside the audio in the session's own directory. Membership preserves playlist repeats.
data class DownloadIndex(val policy: DownloadPolicy = DownloadPolicy(), val excluded: Set<String> = emptySet(),
                         val members: Map<String, List<String>> = emptyMap(), val refreshed: Long = 0,
                         val groups: Map<String, List<DownloadGroup>> = emptyMap(),
                         val excludedDigests: Set<String> = emptySet(),
                         val deviceRules: Map<String, SmartRules> = emptyMap()) {
    // OfflineStore kept only SHA-256 IDs for removed songs. Keep even future matches excluded.
    fun excludes(id: String) = id in excluded || excludedDigests.isNotEmpty() && EarlierDownloads.digest(id) in excludedDigests

    fun allowing(ids: Set<String>): DownloadIndex {
        val digests = if (excludedDigests.isEmpty()) excludedDigests else excludedDigests - ids.map(EarlierDownloads::digest).toSet()
        return copy(excluded = excluded - ids, excludedDigests = digests)
    }

    fun due(now: Long, pauseUntil: Long) = now >= pauseUntil &&
        (refreshed <= 0 || refreshed > now || now - refreshed >= REFRESH_INTERVAL)

    fun backgroundDue(now: Long, pauseUntil: Long, online: Boolean, unmetered: Boolean) =
        policy.scheduled && online && (!policy.unmetered || unmetered) && due(now, pauseUntil)

    fun editing(next: DownloadPolicy) = copy(policy = next, refreshed = 0,
        deviceRules = deviceRules.filterKeys { key -> next.sources.any { it.key == key } },
        groups = groups.filterKeys { key -> next.sources.any { it.key == key } },
        members = members.filterKeys { key -> next.sources.any { it.key == key } })

    fun encode(limit: Int = 8_388_608): ByteArray {
        val sources = JSONArray()
        policy.sources.forEach { list ->
            val row = JSONObject().put("kind", list.kind.name).put("id", list.id).put("name", list.name)
                .put("members", JSONArray(members[list.key].orEmpty()))
            // Keep the legacy members array, but distinguish a source awaiting its first sync.
            if (list.kind == CollectionKind.Device && list.key !in members) row.put("pending", true)
            deviceRules[list.key]?.let { row.put("deviceRules", DeviceList.ruleData(it)) }
            list.importedFilter?.let { row.put("importedFilter", FilteredSection.encode(listOf(it))) }
            groups[list.key]?.let { matches ->
                row.put("groups", JSONArray(matches.map { (parent, positions) ->
                    JSONObject().put("kind", parent.kind.name).put("id", parent.id)
                        .put("name", parent.name).put("positions", JSONArray(positions))
                }))
            }
            sources.put(row)
        }
        val data = JSONObject().put("version", 1).put("sources", sources).put("limit", policy.limitMiB)
            .apply { if (excludedDigests.isNotEmpty()) put("excludedDigests", JSONArray(excludedDigests)) }
            .put("quality", policy.quality.key)
            .apply {
                fun ahead(key: String, setting: ReadAhead) {
                    if (setting.count != 0) put(key, setting.count)
                    if (setting.rateKiBps != 0) put(key + "KiBps", setting.rateKiBps)
                }
                ahead("readAheadWifi", policy.aheadWifi)
                ahead("readAheadCellular", policy.aheadCellular)
                if (policy.cachePlayback) put("cachePlayback", true)
                if (policy.cacheMiB != 512) put("cacheMiB", policy.cacheMiB)
            }
            .put("background", policy.background).put("completeDownloads", policy.completeDownloads).put("waveforms", policy.waveforms).put("unmetered", policy.unmetered).put("excluded", JSONArray(excluded)).put("refreshed", refreshed)
            .toString().toByteArray()
        // Optional navigation data must not prevent saving a previously valid download plan.
        if (data.size > limit && groups.isNotEmpty()) return copy(groups = emptyMap()).encode(limit)
        require(data.size <= limit)
        return data
    }
    companion object {
        const val REFRESH_INTERVAL = 6 * 60 * 60 * 1000L
        fun decode(bytes: ByteArray): DownloadIndex {
            val json = JSONObject(bytes.decodeToString())
            require(json.get("version") == 1)
            fun ids(items: JSONArray) = List(items.length()) { identifier(items.get(it) as String) }
            val members = mutableMapOf<String, List<String>>()
            val groups = mutableMapOf<String, List<DownloadGroup>>()
            val deviceRules = mutableMapOf<String, SmartRules>()
            val sources = json.getJSONArray("sources")
            fun number(key: String) = if (json.has(key)) json.get(key) as Int else 0
            fun ahead(key: String) = ReadAhead(number(key), number(key + "KiBps"))
            val policy = DownloadPolicy(List(sources.length()) { i ->
                val row = sources.getJSONObject(i)
                val source = DownloadCollection(CollectionKind.valueOf(row.getString("kind")), row.get("id") as String, row.get("name") as String,
                    if (row.has("importedFilter")) FilteredSection.decode(row.getString("importedFilter")).single() else null)
                val songs = ids(row.getJSONArray("members"))
                if (row.optBoolean("pending")) {
                    require(source.kind == CollectionKind.Device && songs.isEmpty() && !row.has("deviceRules"))
                } else members[source.key] = songs
                if (row.has("deviceRules")) {
                    require(source.kind == CollectionKind.Device)
                    deviceRules[source.key] = DeviceList.ruleData(row.getJSONObject("deviceRules")).also { require(it.valid) }
                }
                row.optJSONArray("groups")?.let { rows ->
                    require(source.kind == CollectionKind.Filter && rows.length() <= 100)
                    groups[source.key] = rows.objects().map { group ->
                        val parent = DownloadCollection(CollectionKind.valueOf(group.getString("kind")),
                            group.getString("id"), group.getString("name"))
                        val positions = group.getJSONArray("positions")
                        DownloadGroup(parent, List(positions.length()) { positions.get(it) as Int })
                    }.toList()
                }
                source
            }, json.get("limit") as Int, json.get("unmetered") as Boolean, json.opt("waveforms") == true,
                json.opt("background") == true,
                if (json.has("quality")) {
                    val key = json.get("quality") as String
                    StreamQuality.parse(key).also { require(it.key == key) }
                } else StreamQuality(), json.opt("cachePlayback") == true,
                if (json.has("cacheMiB")) json.get("cacheMiB") as Int else 512,
                ahead("readAheadWifi"), ahead("readAheadCellular"),
                completeDownloads = !json.has("completeDownloads") || json.get("completeDownloads") as Boolean)
            val hashes = if (json.has("excludedDigests")) ids(json.getJSONArray("excludedDigests")).toSet() else emptySet()
            require(hashes.all { it.length == 64 && it.all { c -> c in "0123456789abcdef" } })
            return DownloadIndex(policy, ids(json.getJSONArray("excluded")).toSet(), members, json.getLong("refreshed"), groups, hashes, deviceRules)
        }
    }
}

data class DownloadPlan(val index: DownloadIndex, val wanted: List<Track>, val incomplete: Boolean) {
    // A partial or unavailable source cannot authorize deleting a previously downloaded file.
    fun reconcile(saved: List<SavedTrack>, queued: Set<String>): DownloadBatch {
        val byId = saved.associateBy { it.track.id }
        val promotions = mutableListOf<SavedTrack>()
        val keep = saved.filter { !it.cached && (incomplete || it.track.id in queued || !it.automatic) }.mapTo(hashSetOf()) { it.track.id }
        var free = index.policy.bytes - saved.sumOf { if (it.automatic && it.track.id in keep) it.bytes else 0L }
        var limited = free < 0
        val new = mutableListOf<Track>()
        for (track in wanted) {
            if (track.id in keep) continue
            val song = byId[track.id]
            if (song == null) new.add(track)
            else if (song.bytes <= free) {
                keep.add(track.id)
                if (song.cached) promotions.add(song)
                free -= song.bytes
            }
            else limited = true
        }
        return DownloadBatch(saved.filter { it.automatic && it.track.id !in keep }, new, free.coerceAtLeast(0), limited, promotions)
    }
}
data class DownloadBatch(val obsolete: List<SavedTrack>, val missing: List<Track>, val remaining: Long, val limited: Boolean,
                         val promotions: List<SavedTrack>)

suspend fun DroppedNeedle.Session.downloadPlan(index: DownloadIndex, lists: List<DeviceList>,
                                                filters: List<FilteredSection> = emptyList()): DownloadPlan =
    withContext(Dispatchers.Default) {
        val wanted = linkedMapOf<String, Track>()
        val members = mutableMapOf<String, List<String>>()
        val groups = index.groups.toMutableMap()
        val deviceRules = index.deviceRules.toMutableMap()
        var count = 0
        var incomplete = false
        val sources = index.policy.sources.toMutableList()
        for ((position, source) in index.policy.sources.withIndex()) {
            coroutineContext.ensureActive()
            val tracks = when (source.kind) {
                CollectionKind.Playlist -> {
                    val page = playablePlaylist(source.id, automatic = true)
                    if (page.playlistOrder != null) incomplete = true
                    page.tracks
                }
                CollectionKind.Smart -> resolveSmart(id = source.id, automatic = true)
                CollectionKind.Filter -> {
                    val section = source.importedFilter ?: filters.singleOrNull { it.id == source.id }
                    if (section == null) {
                        // The definition may have been removed or saved by a newer client.
                        incomplete = true
                        members[source.key] = index.members[source.key].orEmpty()
                        continue
                    }
                    if (source.importedFilter == null) sources[position] = DownloadCollection.from(section)
                    val (songs, parents) = filterTracks(section)
                    if (parents.isEmpty()) groups.remove(source.key) else groups[source.key] = parents
                    songs
                }
                CollectionKind.Device -> {
                    val list = lists.singleOrNull { it.id == source.id }
                    if (list == null) {
                        // A removed or unreadable definition cannot authorize pruning other offline files.
                        incomplete = true
                        index.members[source.key]?.let { members[source.key] = it }
                        continue
                    }
                    deviceRules[source.key] = list.rules
                    resolveSmart(rules = list.rules, automatic = true)
                }
                else -> collectionTracks(source)
            }
            count += tracks.size
            if (count > 50000) throw SmartLimit()
            members[source.key] = tracks.map { it.id }
            tracks.filterNot { index.excludes(it.id) }.forEach { wanted.putIfAbsent(it.id, it) }
        }
        DownloadPlan(index.copy(policy = index.policy.copy(sources = sources), members = members, groups = groups, deviceRules = deviceRules, refreshed = 0), wanted.values.toList(), incomplete)
    }

suspend fun DroppedNeedle.Session.favoriteIDs(): Set<String> = withContext(Dispatchers.Default) {
    collectionTracks(DownloadCollection(CollectionKind.Favorites), latest = false).mapTo(hashSetOf()) { it.id }
}

// Resolve the whole parent listing before expanding albums or artists. Bound fan-out
// and reject partial snapshots before reconciliation can remove a local file.
private suspend fun DroppedNeedle.Session.filterTracks(section: FilteredSection): Pair<List<Track>, List<DownloadGroup>> {
    val source = section.source(false)
    if (section.kind == SectionKind.Songs) {
        val rules = source.playlistRules
        val songs = if (rules.count > 0) resolveSmart(rules = rules, automatic = true)
        else collectionTracks(DownloadCollection.from(section), order = rules.filter)
        return songs to emptyList()
    }
    val parents = linkedMapOf<String, DownloadCollection>()
    val cursors = hashSetOf<String>()
    var cursor: String? = null
    var total: Int? = null
    do {
        coroutineContext.ensureActive()
        val json = read("library/" + source.destination.name.lowercase(), params = section.collectionParams(cursor))
        val size = json.get("total") as Int
        if (size > 100) throw SmartLimit()
        if (total != null && total != size) throw PlaylistChanged()
        total = size
        val page = source.collections(json, cursor)
        for (pick in page.picks) {
            val parent = requireNotNull(DownloadCollection.from(pick.pin))
            if (parents.put(parent.key, parent) != null) throw PlaylistChanged()
        }
        cursor = page.next
        if (cursor != null && (page.picks.isEmpty() || parents.size >= size || !cursors.add(cursor))) throw PlaylistChanged()
    } while (cursor != null)
    if (parents.size != total) throw PlaylistChanged()
    val songs = mutableListOf<Track>()
    val offsets = mutableMapOf<String, Int>()
    val groups = mutableListOf<DownloadGroup>()
    var count = 0
    for (parent in parents.values) {
        val positions = collectionTracks(parent).map { track ->
            offsets.getOrPut(track.id) {
                if (songs.size >= 10000) throw SmartLimit()
                songs.add(track)
                songs.lastIndex
            }
        }
        count += positions.size
        if (count <= 10000 && positions.isNotEmpty()) groups.add(DownloadGroup(parent, positions))
    }
    // Highly overlapping lists still sync the same audio. Never cache a partial set of groups.
    return songs to if (count <= 10000 && groups.sumOf { it.parent.name.length } <= 16384) groups else emptyList()
}

/** Resolve every page before queuing any audio. Never silently save a partial or different edition. */
suspend fun DroppedNeedle.Session.albumDownloadTracks(album: Pin, loaded: List<Track>): List<Track> {
    require(album.kind == Kind.Album && loaded.isNotEmpty())
    val songs = collectionTracks(requireNotNull(DownloadCollection.from(album)))
    val ids = songs.mapTo(hashSetOf()) { it.id }
    if (loaded.any { it.albumId != album.id || it.id !in ids }) throw PlaylistChanged()
    return songs
}

private suspend fun DroppedNeedle.Session.collectionTracks(source: DownloadCollection, latest: Boolean = source.top,
                                                         order: TrackFilter? = null): List<Track> {
    val params = mutableMapOf("limit" to if (latest) "25" else "100",
        "sort" to if (latest) "date_added" else "album", "order" to if (latest) "desc" else "asc")
    when (source.kind) {
        CollectionKind.Favorites -> params["favorites"] = "true"
        CollectionKind.Recent -> Unit
        CollectionKind.Filter -> {
            params.remove("sort")
            params.remove("order")
            params.putAll(requireNotNull(order).parameters(true))
        }
        CollectionKind.Artist -> params["artist_id"] = source.id
        CollectionKind.Album -> params["album_id"] = source.id
        else -> error("Not a library collection")
    }
    val result = mutableListOf<Track>()
    val ids = hashSetOf<String>()
    val cursors = hashSetOf<String>()
    var total: Int? = null
    while (true) {
        coroutineContext.ensureActive()
        val page = read("library/tracks", params = params)
        val size = page.get("total") as Int
        require(size >= 0 && (total == null || total == size))
        total = size
        val rows = page.getJSONArray("items")
        require(rows.length() <= if (latest) 25 else 100)
        repeat(rows.length()) {
            val track = rows.getJSONObject(it).libraryTrack()
            require(ids.add(track.id) && (source.kind != CollectionKind.Album || source.id == track.albumId))
            result.add(track)
        }
        if (result.size > 10000) throw SmartLimit()
        if (page.isNull("next")) {
            require(result.size == size)
            break
        }
        val after = page.get("next") as String
        require(rows.length() > 0 && result.size < size && after.length in 1..8192 && cursors.add(after))
        if (latest) { require(result.size == 25); break }
        params["after"] = after
    }
    return result
}
