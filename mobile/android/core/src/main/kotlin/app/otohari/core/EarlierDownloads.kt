package app.otohari.core

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import org.json.JSONArray

/** Read-only adapter for the installed phone app's OfflineStore. Never open a saved stream URL. */
class EarlierDownloads private constructor(
    private val folder: File,
    private val rows: List<SavedTrack>,
    val skipped: Int,
    private val jobs: List<Track>,
    val queueUnavailable: Boolean
) {
    val bytes = rows.sumOf { it.bytes }
    val count get() = rows.size
    val pending get() = jobs.size
    val automatic = rows.count { it.automatic }

    fun matches(review: EarlierDownloads) = folder == review.folder && rows == review.rows &&
        skipped == review.skipped && jobs == review.jobs && queueUnavailable == review.queueUnavailable

    /** Only the adapter can access the old database. Never store its paths, URLs or session stamps. */
    data class Extras(val lyrics: String?, val peaks: String?, val cover: ByteArray?)

    private fun saveExtras(library: OfflineLibrary, saved: SavedTrack, extras: Extras) {
        extras.lyrics?.let { raw ->
            runCatching {
                require(raw.length <= 262144)
                val lines = lyricLines(JSONObject(raw))
                if (lines.isNotEmpty()) library.saveLyrics(saved, lines)
            }
        }
        extras.peaks?.let { raw ->
            runCatching {
                require(raw.length <= 8192)
                val array = JSONArray(raw)
                require(array.length() == 112)
                library.saveWaveform(saved, List(112) { (array.get(it) as Number).toFloat() })
            }
        }
        extras.cover?.let { bytes -> runCatching { library.saveCover(saved, bytes) } }
    }

    suspend fun copyInto(library: OfflineLibrary, includePending: Boolean = false,
                         extras: (String) -> Extras? = { null }, progress: (Track, Int, Float) -> Unit): Int {
        var copied = 0
        for ((index, row) in rows.withIndex()) {
            currentCoroutineContext().ensureActive()
            require(validFile(folder, row.file, row.bytes))
            val saved = row.file.inputStream().use { source ->
                library.store(row.track, source, row.bytes, "application/octet-stream") {
                    progress(row.track, count - index, it)
                }
            }
            extras(digest(row.track.id))?.let { saveExtras(library, saved, it) }
            copied++
        }
        currentCoroutineContext().ensureActive()
        if (includePending && jobs.isNotEmpty())
            library.manualQueue(library.scan().mapTo(hashSetOf()) { it.track.id }, jobs)
        return copied
    }

    companion object {
        internal fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).toHexString()

        private val scopeName = Regex("[a-f0-9]{64}")
        private val audioName = Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}[.]audio")

        private fun validFile(folder: File, file: File, bytes: Long) =
            bytes in 1..OfflineLibrary.MAX_BYTES && file.isFile && file.length() == bytes &&
                file.canonicalFile == file && file.parentFile == folder

        suspend fun inspect(directory: File, owner: String, excluded: Set<String>, excludedDigests: Set<String> = emptySet(),
                            queued: Set<String> = emptySet(),
                            pendingJobs: (String, (String, String) -> Unit) -> Unit = { _, _ -> },
                            preferences: (String) -> Map<String, *>): EarlierDownloads {
            require(scopeName.matches(owner))
            val folder = File(directory.canonicalFile, "dn-offline/$owner")
            require(folder.canonicalFile == folder)
            val entries = if (folder.isDirectory) preferences("dn.offline.$owner") else emptyMap<String, Any>()
            val rows = mutableListOf<SavedTrack>()
            var skipped = 0
            for ((key, raw) in entries) {
                currentCoroutineContext().ensureActive()
                if (!key.startsWith("track.")) continue
                try {
                    require(raw is String && raw.length <= 65536)
                    val json = JSONObject(raw)
                    val origin = if (json.has("origin")) json.getString("origin")
                        else if (json.optBoolean("pinned")) "downloaded" else "cached"
                    if (origin == "cached") continue
                    require(origin == "automatic" || origin == "downloaded")
                    val metadata = json.getJSONObject("track")
                    val id = identifier(metadata.get("id") as String)
                    require(key == "track." + digest(id))
                    if (id in excluded || key.removePrefix("track.") in excludedDigests) continue
                    val name = json.getString("file")
                    require(audioName.matches(name))
                    val file = File(folder, name)
                    val size = json.getLong("bytes")
                    require(validFile(folder, file, size) && OfflineLibrary.audioHeader(file))
                    rows += SavedTrack(metadata.earlierTrack(id), file, size, origin == "automatic")
                } catch (_: Exception) { skipped++ }
            }
            val seen = rows.mapTo(hashSetOf()) { it.track.id }
            val jobs = mutableListOf<Track>()
            val context = currentCoroutineContext()
            var bytes = 0L
            val unavailable = try {
                pendingJobs(owner) { id, raw ->
                    context.ensureActive()
                    if (id !in excluded && id !in queued && id !in seen && digest(id) !in excludedDigests) {
                        bytes += raw.toByteArray().size
                        require(bytes <= 8388608 && jobs.size < 10000)
                        try {
                            val metadata = JSONObject(raw)
                            require(raw.isNotEmpty() && raw.length <= 65536 && metadata.get("id") == identifier(id))
                            jobs += metadata.earlierTrack(id)
                            seen.add(id)
                        } catch (_: Exception) { skipped++ }
                    }
                }
                false
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { jobs.clear(); true }
            return EarlierDownloads(folder, rows.sortedBy { it.track.id }, skipped, jobs, unavailable)
        }

        internal fun JSONObject.earlierTrack(id: String): Track {
            fun text(key: String) = opt(key) as? String
            fun number(key: String) = (opt(key) as? Number)?.toDouble()?.takeIf(Double::isFinite)
            val radio = JSONObject().put("artist_mbid", text("artistMbid")).put("genre", text("genre"))
                .put("release_group_mbid", text("releaseGroupMbid")).put("recording_mbid", text("recordingMbid"))
            return Track(id, get("title") as String, text("artist").orEmpty(), text("album").orEmpty(),
                optionalID("albumId").orEmpty(), number("duration")?.takeIf { it > 0 && it <= 604800 },
                Loudness(number("replayGainTrackDb"), number("replayGainTrackPeak")?.takeIf { it > 0 },
                    number("replayGainAlbumDb"), number("replayGainAlbumPeak")?.takeIf { it > 0 }),
                radio.seed(), optInt("trackNumber").takeIf { it > 0 }, optInt("discNumber").takeIf { it > 0 },
                optionalID("artistId"), number("dateAdded")?.takeIf { it > 0 },
                optionalID("albumArtistId"), text("albumArtist")?.trim()?.takeIf { it.isNotEmpty() },
                releaseYear(), sourceFormat(), sourceAudio = sourceAudio(earlier = true))
        }
    }
}
