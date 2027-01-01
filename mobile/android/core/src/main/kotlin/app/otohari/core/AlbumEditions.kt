package app.otohari.core

import org.json.JSONObject

data class AlbumCopy(val pin: Pin, val description: String, val release: String?)
data class AlbumEdition(val release: String, val description: String, val owned: Boolean, val pinned: Boolean,
                        internal val releaseDate: String? = null)
data class EditionSong(val number: String, val title: String, val duration: String, val recording: String? = null,
                       val seconds: Long? = null, val audio: Boolean = true) {
    internal class Origin(val session: Any, val release: String, val group: String?)
    internal var origin: Origin? = null
}

// Match recordings first. Different takes can have the same title, even on one edition.
fun AlbumEdition.songPreviews(songs: List<EditionSong>, library: List<Track>, artist: String, album: String): Map<Int, CatalogItem> {
    if (artist.isBlank() || (owned && library.isEmpty())) return emptyMap()
    return unmatchedSongs(songs, library).associateWith { index ->
        CatalogItem(CatalogKind.Track, songs[index].title.trim(), artist.trim(), album, false)
    }
}

private fun unmatchedSongs(songs: List<EditionSong>, library: List<Track>): List<Int> {
    val recordings = library.mapNotNull { it.seed?.recording }.toSet()
    val titles = library.map { it.title.trim().lowercase() }.toSet()
    val untagged = library.filter { it.seed?.recording == null }.map { it.title.trim().lowercase() }.toSet()
    return songs.indices.filter { index ->
        val song = songs[index]
        val title = song.title.trim().lowercase()
        val matched = if (song.recording == null) title in titles
            else song.recording in recordings || title in untagged
        song.audio && !matched && title.isNotEmpty()
    }
}

private fun JSONObject.clean(key: String) = (opt(key) as? String)?.trim().orEmpty()
private fun Int.trackCount() = when {
    this == 1 -> "1 track"
    this > 1 -> "$this tracks"
    else -> ""
}

internal fun JSONObject.copyLabel(): String = listOf(
    clean("edition_label").ifEmpty { optInt("year").takeIf { it in 1..9999 }?.toString().orEmpty() },
    clean("format").uppercase(), optInt("track_count").trackCount(), clean("sample_track_title")
).filter(String::isNotBlank).joinToString(" · ")

// A library copy is a playable local album. A catalog edition is only a description of a release.
suspend fun DroppedNeedle.Session.albumCopies(pin: Pin): List<AlbumCopy> {
    require(pin.kind == Kind.Album)
    val items = read("library/albums/" + identifier(pin.id) + "/copies").getJSONArray("items")
    return items.objects().mapNotNull { row ->
        val id = row.opt("id") as? String ?: return@mapNotNull null
        if (id == pin.id || row.optInt("track_count") <= 0 || runCatching { identifier(id) }.isFailure) return@mapNotNull null
        val seed = row.seed()
        if (pin.seed?.album != null && seed?.album != null && pin.seed.album != seed.album) return@mapNotNull null
        val copy = Pin(Kind.Album, id, row.clean("title").ifBlank { pin.title },
            row.clean("artist_name").ifBlank { pin.detail }, seed = seed)
        AlbumCopy(copy, row.copyLabel(), row.mbid("release_mbid"))
    }.distinctBy { it.pin.id }
}

fun Pin.forEditions(profile: AlbumProfile?): Pin =
    if (seed?.album == null && profile?.group != null)
        copy(seed = RadioSeed(null, profile.group, null, null)) else this

private fun editionsPath(pin: Pin): String {
    require(pin.kind == Kind.Album)
    val group = pin.seed?.album?.takeIf { it.matches(mbid) }
    return "albums/" + (group ?: identifier(pin.id)) + "/editions"
}

suspend fun DroppedNeedle.Session.albumEditions(pin: Pin): List<AlbumEdition> =
    editionsAt(editionsPath(pin))

private fun CatalogItem.editionsPath(): String {
    require(kind == CatalogKind.Album && group != null && group.matches(mbid))
    return "albums/$group/editions"
}

suspend fun DroppedNeedle.Session.albumEditions(item: CatalogItem) = editionsAt(item.editionsPath())

private suspend fun DroppedNeedle.Session.editionsAt(path: String): List<AlbumEdition> =
    read(path).editions()

private fun JSONObject.editions(): List<AlbumEdition> =
    getJSONArray("items").objects().mapNotNull { row ->
        val release = row.mbid("release_mbid") ?: return@mapNotNull null
        val media = row.optJSONArray("media_formats")
        val formats = (0 until (media?.length() ?: 0)).mapNotNull { media?.opt(it) as? String }.joinToString(" / ")
        val description = listOf(row.clean("disambiguation").ifBlank { row.clean("title") },
            row.clean("date"), row.clean("country"), formats, row.clean("label"),
            row.clean("catalog_number").ifBlank { row.clean("barcode") }, row.optInt("track_count").trackCount())
            .filter(String::isNotBlank).joinToString(" · ").ifBlank { release }
        AlbumEdition(release, description, row.opt("is_owned") == true, row.opt("is_pinned") == true,
            row.clean("date").ifEmpty { null })
    }.distinctBy { it.release }

suspend fun DroppedNeedle.Session.editionSongs(pin: Pin, edition: AlbumEdition) =
    songsAt(editionsPath(pin), edition, pin.seed?.album)

suspend fun DroppedNeedle.Session.editionSongs(item: CatalogItem, edition: AlbumEdition) =
    songsAt(item.editionsPath(), edition, item.group)

private suspend fun DroppedNeedle.Session.songsAt(path: String, edition: AlbumEdition, group: String?): List<EditionSong> {
    require(edition.release.matches(mbid))
    val data = read(path + "/" + edition.release + "/tracks")
    require(data.isNull("selected_release_mbid") || data.mbid("selected_release_mbid") == edition.release)
    return data.editionRows(group, sessionScope)
}

private val videoMedia = setOf("dvd", "dvd-video", "blu-ray", "hd-dvd", "hdv", "vhs", "betamax",
    "video cd", "video-cd", "vcd", "svcd", "laserdisc")

private fun JSONObject.editionRows(group: String?, owner: Any): List<EditionSong> {
    val source = mbid("selected_release_mbid")?.let { EditionSong.Origin(owner, it, group?.takeIf { id -> id.matches(mbid) }) }
    val video = optJSONArray("video_discs").objects().map { it.optInt("disc_number") }.toSet()
    val tracks = getJSONArray("tracks")
    return List(tracks.length()) { i ->
        val row = tracks.getJSONObject(i)
        val disc = row.getInt("disc_number")
        val position = row.getInt("position")
        require(disc > 0 && position > 0)
        val seconds = row.optLong("length").takeIf { it in 1..604800000L }?.div(1000)
        EditionSong(if (disc > 1) "$disc.$position" else position.toString(), row.getString("title"),
            if (seconds == null) "" else (seconds / 60).toString() + ":" + (seconds % 60).toString().padStart(2, '0'),
            row.mbid("recording_id"), seconds, disc !in video && row.clean("media_format").lowercase() !in videoMedia)
            .also { it.origin = source }
    }
}

class MissingAlbumSong internal constructor(val song: EditionSong, val preview: CatalogItem?, val request: CatalogRecording?)

private fun albumCredit(profile: AlbumProfile?, library: List<Track>): String =
    profile?.credit?.takeIf(String::isNotBlank) ?: profile?.artist?.title
        ?: library.firstNotNullOfOrNull { it.albumArtistName?.takeIf(String::isNotBlank) }
        ?: library.map { it.artist.trim() }.distinct().singleOrNull().orEmpty()

fun DroppedNeedle.Session.editionRequest(song: EditionSong, sample: CatalogItem): CatalogRecording? {
    val source = song.origin ?: return null
    if (source.session !== sessionScope || !song.audio || song.recording == null || sample.artist.isBlank() ||
        sample.title.isBlank() || sample.title != song.title.trim() || sample.kind != CatalogKind.Track) return null
    return CatalogRecording(sessionScope, song.recording, sample.title, sample.artist, sample.context,
        source.group, source.release, null,
        song.seconds?.takeIf { it > 0 }, true)
}

private fun JSONObject.selectedRelease(): String? =
    if (isNull("selected_release_mbid")) null else requireNotNull(mbid("selected_release_mbid"))

private suspend fun DroppedNeedle.Session.currentEdition(pin: Pin, group: String?, exact: String?): List<EditionSong> {
    val id = group ?: identifier(pin.id)
    val path = "albums/$id/editions"
    val release = exact ?: run {
        val response = mutate("GET", listOf("albums", id, "tracks"))
        when (response.status) {
            200 -> {
                val data = response.json()
                if (data.selectedRelease() != null) return data.editionRows(group, sessionScope)
            }
            404, 405, 501 -> Unit
            else -> return emptyList()
        }
        // Older servers sometimes expose only the edition index. Never guess among variants.
        val index = read(path)
        index.selectedRelease() ?: run {
            val all = index.editions()
            (all.singleOrNull { it.owned } ?: all.singleOrNull())?.release ?: return emptyList()
        }
    }
    return songsAt(path, AlbumEdition(release, "", true, false), group)
}

// Only the completed, unfiltered library list may be compared with a catalog edition.
// The result is never part of the playable list, queue, download or shuffle source.
suspend fun DroppedNeedle.Session.missingAlbumSongs(pin: Pin, profile: AlbumProfile?, library: List<Track>): List<MissingAlbumSong> {
    if (offlineOnly || pin.kind != Kind.Album || library.isEmpty() || library.any { it.albumId != pin.id } ||
        library.distinctBy { it.id }.size != library.size || profile?.trackCount?.let { it != library.size } == true)
        return emptyList()
    val groups = (library.mapNotNull { it.seed?.album } + listOfNotNull(profile?.group, pin.seed?.album)).distinct()
    if (groups.size > 1 || groups.any { !it.matches(mbid) }) return emptyList()
    val songs = currentEdition(pin, groups.singleOrNull(), profile?.release)
    val artist = albumCredit(profile, library)
    val occupied = library.mapNotNull { track ->
        val disc = track.discNumber ?: 1
        track.trackNumber?.let { if (disc > 1) "$disc.$it" else it.toString() }
    }.toSet()
    val slots = songs.groupingBy { it.number }.eachCount()
    val seen = mutableSetOf<String>()
    return unmatchedSongs(songs, library).mapNotNull { index ->
        val song = songs[index]
        if (song.number in occupied || slots[song.number] != 1 || song.recording?.let { !seen.add(it) } == true)
            return@mapNotNull null
        val sample = if (artist.isBlank()) null else CatalogItem(CatalogKind.Track, song.title.trim(), artist, pin.title, false)
        MissingAlbumSong(song, sample, sample?.let { editionRequest(song, it) })
    }
}
