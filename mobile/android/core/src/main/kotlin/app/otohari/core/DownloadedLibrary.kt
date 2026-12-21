package app.otohari.core

/** Build from completed files only. Local group keys are for navigation within this index. */
class DownloadedLibrary(songs: List<Track>, internal val index: DownloadIndex?, internal val feedback: FeedbackLedger,
                        played: List<String> = emptyList()) {
    internal val saved = songs.distinctBy { it.id }
    internal val byID = saved.associateBy { it.id }
    internal val recentPlays = played.distinct().mapNotNull(byID::get)
    internal val albumOrder = compareBy<Track>({ it.discNumber ?: 1 }, { it.trackNumber ?: Int.MAX_VALUE },
        { it.title.lowercase() }, { it.id })
    internal val sequence = compareBy<Track>({ it.album.lowercase() }, { it.albumId }).then(albumOrder)

    // Share completed-file groups across every local section on this board.
    private val albums by lazy { contents(LibraryBlock.Albums).picks }
    private val artists by lazy { contents(LibraryBlock.Artists).picks }
    private val contributors by lazy { contents(LibraryBlock.Artists, ArtistScope.Contributors).picks }
    private val credits by lazy { contents(LibraryBlock.Artists, ArtistScope.All).picks }

    fun filtered(section: FilteredSection): FilteredDownloads? {
        if (!section.valid) return null
        val key = DownloadCollection.from(section).key
        val synced = index?.policy?.sources?.any { it.key == key } == true
        val members = if (synced) index?.members?.get(key) else null
        // Like 1.8, names and printed credits can be browsed offline without
        // syncing a section. Never use song flags as album or artist feedback.
        if (!synced && section.kind != SectionKind.Songs && section.rules.count == 0) {
            val parents = when {
                section.kind == SectionKind.Albums -> albums
                section.scope == ArtistScope.Contributors -> contributors
                section.scope == ArtistScope.All -> credits
                else -> artists
            }
            return section.localParents(parents, byID)
        }
        if (section.kind == SectionKind.Songs && section.rules.canEvaluateSaved()) {
            var missing = false
            val confirmed by lazy { members.orEmpty().toHashSet() }
            val ids = section.savedIDs(saved, feedback) { id ->
                missing = true
                id in confirmed && index?.excludes(id) != true
            }
            val note = when {
                missing && members != null -> InterfaceLabel.SavedSyncDetails
                missing -> InterfaceLabel.SavedMissingDetails
                ids.isEmpty() -> InterfaceLabel.SavedNoMatches
                else -> null
            }
            return FilteredDownloads(section.name, ids, byID, note)
        }
        // Preserve DN membership, ordering and exclusions for synced collections.
        val ids = members.orEmpty().distinct().filter { it in byID && index?.excludes(it) != true }
        val note = when {
            members == null -> InterfaceLabel.SavedKeepMatches
            ids.isEmpty() -> InterfaceLabel.SavedSyncEmpty
            else -> InterfaceLabel.SavedSyncTracks
        }
        val groups = if (members != null && ids.isNotEmpty())
            grouped(section, members, ids, index?.groups?.get(key)) else null
        return FilteredDownloads(section.name, ids, byID, note, groups)
    }

    // Old indexes contain only the union of songs. Never infer a contributor from an album credit.
    private fun grouped(section: FilteredSection, members: List<String>, ids: List<String>,
                        groups: List<DownloadGroup>?): LibraryContents? {
        if (groups.isNullOrEmpty() || groups.size > 100 || section.kind == SectionKind.Songs) return null
        val album = section.kind == SectionKind.Albums
        val kind = if (album) CollectionKind.Album else CollectionKind.Artist
        val allowed = ids.toHashSet()
        val parents = hashSetOf<String>()
        val covered = hashSetOf<String>()
        var count = 0
        val picks = groups.mapNotNull { (parent, positions) ->
            count += positions.size
            if (count > 10000 || parent.kind != kind || !parents.add(parent.id) ||
                positions.distinct().size != positions.size) return null
            val tracks = positions.mapNotNull { offset ->
                val id = members.getOrNull(offset) ?: return null
                if (id !in allowed) null else byID[id]
            }
            if (album && tracks.any { it.albumId != parent.id }) return null
            if (tracks.isEmpty()) return@mapNotNull null
            tracks.forEach { covered.add(it.id) }
            Pick(Pin(if (album) Kind.Album else Kind.Artist, parent.id, parent.name), section.name, tracks)
        }
        return if (covered == allowed) LibraryContents(picks) else null
    }

    // A completed sync owns the order, including an empty result. Legacy indexes
    // lack rule metadata. New snapshots stop being authoritative after a rule edit.
    fun deviceTracks(list: DeviceList, confirmed: List<String>): List<Track> {
        val key = DownloadCollection.from(list.pin)!!.key
        val rules = list.rules
        val members = index?.members?.get(key)?.takeIf {
            index.policy.sources.any { it.key == key } && (index.deviceRules[key] ?: rules) == rules
        }
        fun available(ids: List<String>) = ids.asSequence().filterNot { index?.excludes(it) == true }
            .mapNotNull(byID::get).take(rules.limit ?: Int.MAX_VALUE).toList()
        if (members != null) return available(members)
        // The caller reads only cached results for this exact listener and definition.
        if (!rules.canEvaluateSaved() || rules.filter.oldestFavorites) return available(confirmed)
        val evidence by lazy { confirmed.toHashSet() }
        val ids = rules.savedIDs(saved, feedback, rules.scope?.query.orEmpty(),
            rules.scope?.favorites == true, checkMissing = true) { it in evidence }
        return available(ids)
    }

    fun playlistPage(lists: List<DeviceList>, matches: Map<String, List<String>>): LibraryContents {
        val synced = contents(LibraryBlock.Playlists).picks.filterNot { it.pin.kind == Kind.LocalSmart }
        val device = lists.mapNotNull { list ->
            val tracks = deviceTracks(list, matches[list.id].orEmpty())
            if (tracks.isEmpty()) null else Pick(list.pin, LibraryBlock.Playlists.title, tracks)
        }
        val rows = (synced + device).sortedWith(compareBy({ it.pin.title.lowercase() }, { it.pin.key }))
        return LibraryContents(rows, note = if (rows.isEmpty()) InterfaceLabel.SavedPlaylistHint else null)
    }

    fun artistPage(scope: ArtistScope): LibraryContents = when (scope) {
        ArtistScope.Albums -> LibraryContents(artists)
        ArtistScope.Contributors -> LibraryContents(contributors)
        ArtistScope.All -> LibraryContents(credits)
    }

    fun contents(block: LibraryBlock): LibraryContents = contents(block, ArtistScope.Albums)

    private fun contents(block: LibraryBlock, scope: ArtistScope): LibraryContents {
        if (block == LibraryBlock.Played) return LibraryContents(
            recentPlays.map { Pick(it.pin(), block.title) }, recentPlays,
            note = if (recentPlays.isEmpty()) InterfaceLabel.SavedHistoryHint else null)
        if (block == LibraryBlock.Tracks || block == LibraryBlock.Favorites) {
            val list = saved.filter { block == LibraryBlock.Tracks || feedback[it.id, FeedbackField.Favorite]?.value == 1 }
                .sortedBy { it.title.lowercase() }
            return LibraryContents(list.map { Pick(it.pin(), block.title) }, list)
        }
        if (block == LibraryBlock.Playlists) {
            val lists = index?.policy?.sources.orEmpty().mapNotNull { collection ->
                val kind = when (collection.kind) {
                    CollectionKind.Playlist -> Kind.Playlist
                    CollectionKind.Smart -> Kind.Smart
                    CollectionKind.Device -> Kind.LocalSmart
                    else -> return@mapNotNull null
                }
                val tracks = index?.members?.get(collection.key).orEmpty().filterNot { index?.excludes(it) == true }.mapNotNull(byID::get)
                if (tracks.isEmpty()) return@mapNotNull null
                Pick(Pin(kind, collection.id, collection.name), block.title, tracks)
            }
            return LibraryContents(lists.sortedBy { it.pin.title.lowercase() },
                note = if (lists.isEmpty()) InterfaceLabel.SavedPlaylistHint else null)
        }
        val groups = linkedMapOf<String, MutableList<Track>>()
        val credits = mutableMapOf<String, String>()
        val album = block == LibraryBlock.Albums || block == LibraryBlock.Added
        for (track in saved) {
            val artist = track.albumArtistName?.takeIf { it.isNotBlank() } ?: track.artist
            if (block == LibraryBlock.Artists) {
                val albumID = track.albumArtistId ?: track.artistId?.takeIf { track.artist == artist }
                val albumKey = albumID?.let { "id:$it" } ?: "name:$artist"
                if (scope != ArtistScope.Contributors) {
                    credits[albumKey] = artist
                    groups.getOrPut(albumKey) { mutableListOf() }.add(track)
                }
                if (scope != ArtistScope.Albums && track.artist.isNotBlank()) {
                    val distinct = if (track.artistId != null && albumID != null) track.artistId != albumID
                        else !track.artist.equals(artist, ignoreCase = true)
                    if (distinct) {
                        val key = track.artistId?.let { "id:$it" } ?: "name:${track.artist}"
                        credits.putIfAbsent(key, track.artist)
                        groups.getOrPut(key) { mutableListOf() }.add(track)
                    }
                }
                continue
            }
            val key = when {
                album -> track.albumId.takeIf(String::isNotEmpty)?.let { "id:$it" } ?: run { "name:${artist.length}:$artist${track.album}" }
                else -> track.seed?.genre.orEmpty().lowercase()
            }
            groups.getOrPut(key) { mutableListOf() }.add(track)
        }
        val lists = groups.mapNotNull { (id, tracks) ->
            val first = tracks.first()
            val artist = (first.albumArtistName ?: first.artist).ifBlank { "Unknown artist" }
            val pin = when {
                album -> Pin(Kind.Album, id, first.album.ifBlank { "Unknown album" }, artist)
                block == LibraryBlock.Artists -> Pin(Kind.Artist, id, credits.getValue(id).ifBlank { "Unknown artist" })
                else -> Pin(Kind.Genre, id, first.seed?.genre ?: "Missing genre")
            }
            val added = tracks.mapNotNull { it.dateAdded }.maxOrNull()
            if (block == LibraryBlock.Added && added == null) return@mapNotNull null
            Pick(pin, block.title, tracks.sortedWith(sequence)) to (added ?: 0.0)
        }.sortedWith(compareByDescending<Pair<Pick, Double>> { if (block == LibraryBlock.Added) it.second else 0.0 }
            .thenBy { it.first.pin.title.lowercase() }.thenBy { it.first.pin.key }).map { it.first }
        return LibraryContents(lists, note = if (block == LibraryBlock.Added && lists.isEmpty())
            InterfaceLabel.SavedUnknownDate else null)
    }
}
