package app.otohari.core

/** Build from completed files only. Local group keys are for navigation within this index. */
class DownloadedLibrary(songs: List<Track>, internal val index: DownloadIndex?, internal val feedback: FeedbackLedger,
                        played: List<String> = emptyList()) {
    internal val saved = songs.distinctBy { it.id }
    internal val byID = saved.associateBy { it.id }
    internal val recentPlays = played.distinct().mapNotNull(byID::get)
    internal val sequence = compareBy<Track>({ it.album.lowercase() }, { it.albumId }, { it.discNumber ?: 1 },
        { it.trackNumber ?: Int.MAX_VALUE }, { it.title.lowercase() }, { it.id })

    fun filtered(section: FilteredSection): FilteredDownloads? {
        if (!section.valid) return null
        val key = DownloadCollection.from(section).key
        val members = if (index?.policy?.sources?.any { it.key == key } == true) index.members[key] else null
        if (section.kind == SectionKind.Songs && section.rules.canEvaluateSaved()) {
            var missing = false
            val confirmed by lazy { members.orEmpty().toHashSet() }
            val ids = section.savedIDs(saved, feedback) { id ->
                missing = true
                id in confirmed && index?.excludes(id) != true
            }
            val note = when {
                missing && members != null -> "Using the last DN sync for songs with missing details."
                missing -> "Some songs lack details. Use Refresh song details or Keep offline while connected."
                ids.isEmpty() -> "No matches in downloaded music."
                else -> ""
            }
            return FilteredDownloads(section.name, ids, byID, note)
        }
        // Track files alone cannot establish an artist credit, album rating or server play history.
        val ids = members.orEmpty().distinct().filter { it in byID && index?.excludes(it) != true }
        val note = when {
            members == null -> "Choose Keep offline while connected to save these matches."
            ids.isEmpty() -> "No downloaded tracks from the last sync."
            else -> "Downloaded tracks from the last DN sync."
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

    fun contents(block: LibraryBlock): LibraryContents {
        if (block == LibraryBlock.Played) return LibraryContents(
            recentPlays.map { Pick(it.pin(), block.title) }, recentPlays,
            note = if (recentPlays.isEmpty()) "Save recent plays in Downloads while connected." else "")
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
                note = if (lists.isEmpty()) "Use Keep offline on a playlist to see its saved songs here." else "")
        }
        val groups = linkedMapOf<String, MutableList<Track>>()
        val album = block == LibraryBlock.Albums || block == LibraryBlock.Added
        for (track in saved) {
            val artist = track.albumArtistName ?: track.artist
            val key = when {
                album -> track.albumId.takeIf(String::isNotEmpty)?.let { "id:$it" } ?: run { "name:${artist.length}:$artist${track.album}" }
                block == LibraryBlock.Artists -> (track.albumArtistId ?: track.artistId?.takeIf { track.artist == artist })?.let { "id:$it" }
                    ?: "name:$artist"
                else -> track.seed?.genre.orEmpty().lowercase()
            }
            groups.getOrPut(key) { mutableListOf() }.add(track)
        }
        val lists = groups.mapNotNull { (id, tracks) ->
            val first = tracks.first()
            val artist = (first.albumArtistName ?: first.artist).ifBlank { "Unknown artist" }
            val pin = when {
                album -> Pin(Kind.Album, id, first.album.ifBlank { "Unknown album" }, artist)
                block == LibraryBlock.Artists -> Pin(Kind.Artist, id, artist)
                else -> Pin(Kind.Genre, id, first.seed?.genre ?: "Missing genre")
            }
            val added = tracks.mapNotNull { it.dateAdded }.maxOrNull()
            if (block == LibraryBlock.Added && added == null) return@mapNotNull null
            Pick(pin, block.title, tracks.sortedWith(sequence)) to (added ?: 0.0)
        }.sortedWith(compareByDescending<Pair<Pick, Double>> { if (block == LibraryBlock.Added) it.second else 0.0 }
            .thenBy { it.first.pin.title.lowercase() }.thenBy { it.first.pin.key }).map { it.first }
        return LibraryContents(lists, note = if (block == LibraryBlock.Added && lists.isEmpty())
            "No saved albums have a known library addition date." else "")
    }
}
