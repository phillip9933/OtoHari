package app.otohari.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.json.JSONArray

// Only the most recent manual batch has known failures. A paused queue on disk
// may also contain songs we never attempted, including after a cold start.
class ManualDownloadFailures {
    private val ids = mutableSetOf<String>()
    fun begin() = ids.clear()
    fun record(track: Track) { ids.add(track.id) }
    fun remaining(unfinished: List<Track>): List<Track> {
        if (ids.isEmpty()) return emptyList()
        val retry = unfinished.filter { it.id in ids }.distinctBy { it.id }
        ids.retainAll(retry.map { it.id }.toSet())
        return retry
    }
}

data class SavedTrack(val track: Track, val file: File, val bytes: Long, val automatic: Boolean = false, val cached: Boolean = false)

/** Bind confirmation to exact files, including their origin. A fresh copy with the same ID is not selected. */
class SavedCopyBatch private constructor(val files: List<SavedTrack>) {
    val canKeep get() = files.any { it.cached || it.automatic }
    fun current(local: Map<String, SavedTrack>) = files.all { local[it.track.id] == it }

    companion object {
        fun select(tracks: List<Track>, local: Map<String, SavedTrack>): SavedCopyBatch? {
            if (tracks.isEmpty()) return null
            val files = tracks.distinctBy { it.id }.map { track ->
                local[track.id]?.takeIf { it.track == track } ?: return null
            }
            return SavedCopyBatch(files)
        }
    }
}

class DownloadLimit : IOException()
class DownloadDenied : IOException()

/** A directory becomes visible only after both the audio and its metadata are complete. */
class OfflineLibrary(private val root: File) {
    companion object {
        const val MAX_BYTES = 1024L * 1024 * 1024
        private const val HEADROOM = 64L * 1024 * 1024
        // Opportunistic storage should never reclaim caches belonging to other apps.
        fun stagingSpace(file: File) = file.usableSpace - HEADROOM
        internal fun audioHeader(file: File): Boolean {
            val magic = ByteArray(12)
            file.inputStream().use { java.io.DataInputStream(it).readFully(magic) }
            val header = String(magic, Charsets.ISO_8859_1)
            return listOf("ID3", "fLaC", "RIFF", "FORM", "caff", "OggS").any { header.startsWith(it) } ||
                header.substring(4, 8) == "ftyp" || (magic[0].toInt() == -1 && magic[1].toInt() and 0xe0 == 0xe0)
        }
        private val http = OkHttpClient.Builder().addNetworkInterceptor(app.otohari.core.ServerAddress.localRoute).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build()
    }

    fun scan(): List<SavedTrack> = root.listFiles().orEmpty().mapNotNull { folder ->
        if (!folder.isDirectory || !folder.name.startsWith("song-")) return@mapNotNull null
        runCatching {
            val file = File(folder, "audio")
            val metadata = File(folder, "track.json")
            require(metadata.length() in 1..65536L)
            val json = JSONObject(metadata.readText())
            val bytes = json.getLong("bytes")
            require(bytes in 1..MAX_BYTES && file.isFile && file.length() == bytes)
            val track = Pins.decode(json.getString("song")).single().also { require(it.kind == Kind.Track) }.track()
            identifier(track.id)
            if (track.albumId.isNotEmpty()) identifier(track.albumId)
            SavedTrack(track, file, bytes, File(folder, "automatic").isFile, File(folder, "cached").isFile)
        }.getOrNull()
    }.sortedByDescending { it.file.lastModified() }.distinctBy { it.track.id }

    internal suspend fun store(track: Track, input: InputStream, length: Long, mime: String, automaticBudget: Long? = null,
                               converted: Boolean = false, progress: (Float) -> Unit): SavedTrack {
        identifier(track.id)
        // DN encodes on demand and usually cannot provide the final byte count.
        val streaming = converted && length == -1L
        require((streaming || length in 1..MAX_BYTES) && (mime.startsWith("audio/") || mime == "application/octet-stream" || mime == "application/ogg"))
        if (automaticBudget != null && length > automaticBudget) throw DownloadLimit()
        check(root.isDirectory || root.mkdirs())
        val available = stagingSpace(root)
        check(available >= (if (streaming) 1 else length))
        if (streaming) progress(-1f)
        val key = UUID.randomUUID()
        val staging = File(root, ".saving-$key")
        check(staging.mkdir())
        try {
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            var percent = -1
            File(staging, "audio").outputStream().use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n == -1) break
                    total += n
                    if (streaming) {
                        if (automaticBudget != null && total > automaticBudget) throw DownloadLimit()
                        require(total <= MAX_BYTES && total <= available)
                    } else require(total <= length)
                    output.write(buffer, 0, n)
                    if (streaming) continue
                    val newPercent = (100 * total / length).toInt()
                    if (newPercent != percent) {
                        percent = newPercent
                        progress(percent / 100f)
                    }
                }
                require(total > 0 && (streaming || total == length))
                output.fd.sync()
            }
            return commit(track, staging, total, automatic = automaticBudget != null)
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private suspend fun commit(track: Track, staging: File, bytes: Long, automatic: Boolean = false,
                               cached: Boolean = false): SavedTrack {
        require(audioHeader(File(staging, "audio")))
        val meta = JSONObject().put("bytes", bytes).put("song", Pins.encode(listOf(track.pin()))).toString()
        require(meta.toByteArray().size <= 65536)
        File(staging, "track.json").writeText(meta)
        if (automatic) check(File(staging, "automatic").createNewFile())
        if (cached) check(File(staging, "cached").createNewFile())
        val target = File(root, "song-" + UUID.randomUUID())
        currentCoroutineContext().ensureActive()
        check(staging.renameTo(target))
        return SavedTrack(track, File(target, "audio"), bytes, automatic, cached)
    }

    /** Private staging lives on the same filesystem, allowing an atomic move without a second audio copy. */
    fun captureFile(): File {
        check(root.isDirectory || root.mkdirs())
        return File.createTempFile(".saving-stream-", ".part", root)
    }

    suspend fun installCache(track: Track, file: File, bytes: Long, protected: Set<String>,
                             ahead: AheadProfile? = null): List<SavedTrack>? {
        identifier(track.id)
        require(file.parentFile == root && file.name.startsWith(".saving-stream-") && file.isFile &&
            bytes in 1..MAX_BYTES && file.length() == bytes)
        val index = loadIndex()
        val enabled = if (ahead == null) index.policy.cachePlayback
            else ahead.settings.count > 0 && index.policy.ahead(ahead.cellular) == ahead.settings
        if (!enabled || index.excludes(track.id) || bytes > index.policy.cacheBytes) return null
        val songs = scan()
        if (songs.any { it.track.id == track.id }) return null
        val victims = evictions(songs, index.policy.cacheBytes - bytes, protected)
        val staging = File(root, ".saving-" + UUID.randomUUID())
        check(staging.mkdir())
        try {
            check(file.renameTo(File(staging, "audio")))
            val added = commit(track, staging, bytes, cached = true)
            try {
                victims.forEach(::remove)
            } catch (e: Exception) {
                remove(added)
                throw e
            }
            return listOf(added) + (songs - victims.toSet())
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun evictions(songs: List<SavedTrack>, limit: Long, protected: Set<String>): List<SavedTrack> {
        val cached = songs.filter { it.cached && !it.automatic }
        var excess = cached.sumOf { it.bytes } - limit
        if (excess <= 0) return emptyList()
        val candidates = cached.filterNot { it.track.id in protected }
            .map { it to companion(it, "cached").lastModified() }.sortedBy { it.second }
        val result = mutableListOf<SavedTrack>()
        for ((song, _) in candidates) {
            result.add(song)
            excess -= song.bytes
            if (excess <= 0) return result
        }
        throw DownloadLimit()
    }

    fun trimCache(limit: Long, protected: Set<String>): Boolean {
        require(limit >= 0)
        val songs = scan()
        val reserved = songs.filter { it.cached && it.track.id in protected }.sumOf { it.bytes }
        evictions(songs, maxOf(limit, reserved), protected).forEach(::remove)
        return reserved <= limit
    }

    fun touchCache(song: SavedTrack) {
        if (song.cached) companion(song, "cached").setLastModified(System.currentTimeMillis())
    }

    fun promoteCache(song: SavedTrack) {
        require(song.cached && !song.automatic)
        check(companion(song, "cached").renameTo(companion(song, "automatic")))
    }

    fun localLibrary(): DownloadedLibrary {
        val songs = scan()
        val index = runCatching { loadIndex() }.getOrNull()
        val feedback = runCatching { loadFeedback() }.getOrDefault(FeedbackLedger())
        val played = runCatching { loadPlayed(songs) }.getOrNull().orEmpty()
        return DownloadedLibrary(songs.map { it.track }, index, feedback, played)
    }

    suspend fun download(session: DroppedNeedle.Session, track: Track, automaticBudget: Long? = null,
                         quality: StreamQuality = StreamQuality(), progress: (Float) -> Unit): SavedTrack =
        downloadWith(http, session, track, automaticBudget, quality, progress)

    internal suspend fun downloadWith(client: okhttp3.Call.Factory, session: DroppedNeedle.Session, track: Track,
                                      automaticBudget: Long?, quality: StreamQuality, progress: (Float) -> Unit): SavedTrack {
        if (session.offlineOnly) throw java.net.ConnectException("Offline mode")
        suspend fun attempt(profile: StreamQuality): SavedTrack? {
            val request = session.downloadRequest(track, profile)
            val converted = profile.codec != Codec.Original
            return withContext(Dispatchers.IO) {
                val call = client.newCall(request)
                val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { call.cancel() }
                }
                try {
                    call.execute().use { response ->
                        if (response.code == 401) throw SessionExpired()
                        if (response.code == 403) throw DownloadDenied()
                        if (converted && response.code == 409) return@use null
                        val body = response.body ?: throw IOException()
                        if (response.code != 200 || response.header("Content-Range") != null ||
                            !(response.header("Content-Encoding") ?: "identity").equals("identity", ignoreCase = true))
                            throw IOException()
                        store(track, body.byteStream(), body.contentLength(),
                            response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase(),
                            automaticBudget, converted, progress)
                    }
                } finally { cancellation.cancel() }
            }
        }
        // Only a conversion refusal may retry. Recheck the listener's download grant first.
        return attempt(quality) ?: requireNotNull(attempt(StreamQuality()))
    }

    // Optional companions share the lifetime of the saved song. Never build paths from DN IDs.
    private fun companion(song: SavedTrack, name: String): File {
        val folder = requireNotNull(song.file.parentFile)
        require(folder.parentFile == root && folder.name.startsWith("song-") && song.file.name == "audio")
        require(song.file.isFile && song.file.length() == song.bytes)
        return File(folder, name)
    }

    private fun write(file: File, bytes: ByteArray, limit: Int) {
        require(bytes.size in 1..limit)
        val temp = File(file.parentFile, "." + file.name + ".part")
        try {
            temp.writeBytes(bytes)
            check(temp.renameTo(file))
        } finally { temp.delete() }
    }

    fun refreshDetails(song: SavedTrack, updated: Track) {
        require(updated.id == song.track.id && identifier(updated.albumId) == updated.albumId)
        require(song.track.albumId.isEmpty() || updated.albumId == song.track.albumId)
        val file = companion(song, "track.json")
        require(file.length() in 1..65536L)
        val json = JSONObject(file.readText())
        val previous = Pins.decode(json.getString("song")).single()
        require(previous.kind == Kind.Track && previous.track() == song.track && json.getLong("bytes") == song.bytes)
        val encoded = Pins.encode(listOf(updated.pin()))
        require(Pins.decode(encoded).single().track() == updated)
        write(file, json.put("song", encoded).toString().toByteArray(), 65536)
    }

    // One unsigned byte per shaped RMS bar. Version the filename when the algorithm changes.
    fun saveWaveform(song: SavedTrack, peaks: List<Float>) {
        require(peaks.size == 112 && peaks.all { it in 0f..1f })
        write(companion(song, "peaks-v2"), ByteArray(112) { (peaks[it] * 255 + .5f).toInt().toByte() }, 112)
    }

    fun savedWaveform(song: SavedTrack): List<Float>? = runCatching {
        val file = companion(song, "peaks-v2")
        require(file.length() == 112L)
        file.readBytes().also { require(it.size == 112) }.map { (it.toInt() and 255) / 255f }
    }.getOrNull()

    fun removeLyrics(song: SavedTrack) {
        companion(song, "lyrics.json").delete()
    }

    fun saveLyrics(song: SavedTrack, lines: List<LyricLine>) {
        require(lines.size in 1..10000)
        val json = JSONArray()
        for (line in lines) {
            val row = JSONObject().put("text", line.text).put("start", line.startMs).put("end", line.endMs)
            if (line.words.isNotEmpty()) {
                val words = JSONArray()
                line.words.forEach { words.put(JSONArray().put(it.text).put(it.startMs).put(it.endMs)) }
                row.put("words", words)
            }
            json.put(row)
        }
        write(companion(song, "lyrics.json"), json.toString().toByteArray(), 524288)
    }

    fun savedLyrics(song: SavedTrack): List<LyricLine>? = runCatching {
        val file = companion(song, "lyrics.json")
        require(file.length() in 1..524288L)
        val json = JSONArray(file.readText())
        require(json.length() in 1..10000)
        List(json.length()) {
            val row = json.getJSONObject(it)
            val start = if (row.has("start")) row.getLong("start") else null
            require(start == null || start in 0..86400000L)
            val end = if (row.has("end")) row.getLong("end") else null
            require(end == null || (start != null && end in (start + 1)..86400000L))
            val text = row.getString("text")
            val words = row.optJSONArray("words")?.let { parts ->
                List(parts.length()) { i ->
                    val part = parts.getJSONArray(i)
                    val from = if (part.isNull(1)) null else part.getLong(1)
                    val to = if (part.isNull(2)) null else part.getLong(2)
                    require(from == null && to == null || from != null && from in 0..86400000L &&
                        to != null && to in from..86400000L)
                    LyricPhrase(part.getString(0), from, to)
                }
            }.orEmpty()
            require(words.isEmpty() || words.joinToString("") { it.text } == text)
            LyricLine(text, start, end, words)
        }
    }.getOrNull()

    fun saveCover(song: SavedTrack, data: ByteArray) =
        write(companion(song, "cover"), data, 2097152)

    fun savedCover(song: SavedTrack): ByteArray? = runCatching {
        companion(song, "cover").takeIf { it.length() in 1..2097152L }?.readBytes()
    }.getOrNull()

    fun shareCover(from: SavedTrack, to: SavedTrack, link: (String, String) -> Unit): Boolean = runCatching {
        require(from.track.artworkId == to.track.artworkId)
        val original = companion(from, "cover")
        require(original.length() in 1..2097152L)
        link(original.path, companion(to, "cover").path)
        true
    }.getOrDefault(false)

    /** Called under the storage lock. Return only new transfers, never older paused work. */
    suspend fun prepareManual(tracks: List<Track>, local: Map<String, SavedTrack>): List<Track> {
        val requested = tracks.distinctBy { it.id }
        val missing = requested.filterNot { it.id in local }
        // Reject an oversized or damaged journal before changing any retention markers.
        currentCoroutineContext().ensureActive()
        if (missing.isNotEmpty()) manualQueue(local.keys, missing)
        for (track in requested) {
            currentCoroutineContext().ensureActive()
            local[track.id]?.takeIf { it.cached || it.automatic }?.let(::makeManual)
        }
        return missing
    }

    fun makeManual(song: SavedTrack) {
        require(song.automatic || song.cached)
        check(companion(song, if (song.cached) "cached" else "automatic").delete())
    }

    fun removeAutomatic(song: SavedTrack) {
        require(song.automatic && companion(song, "automatic").isFile)
        remove(song)
    }

    // Keep only the generated directory names in playback order. A deleted or replaced copy
    // cannot reappear in history, even if a new download has the same library ID.
    private val playedFile get() = File(root, "recent-downloads.json")

    fun savePlayed(songs: Map<String, SavedTrack>, times: Map<String, Double>): Int {
        val rows = times.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(100).map { (id, _) ->
                val song = songs.getValue(id)
                require(song.track.id == id)
                companion(song, "track.json").parentFile!!.name
            }
        if (rows.isEmpty()) clearPlayed()
        else write(playedFile, JSONArray(rows).toString().toByteArray(), 16384)
        return rows.size
    }

    fun loadPlayed(songs: List<SavedTrack>): List<String>? {
        if (!playedFile.exists()) return null
        require(playedFile.length() in 1..16384)
        val rows = JSONArray(playedFile.readText())
        require(rows.length() <= 100)
        val names = List(rows.length()) { rows.getString(it) }.toSet()
        val ids = mutableMapOf<String, String>()
        // scan() already validated the audio. Never open a path read from this index.
        for (song in songs) {
            val folder = song.file.parentFile ?: continue
            if (folder.name in names && folder.parentFile == root) ids[folder.name] = song.track.id
        }
        return names.mapNotNull(ids::get).distinct()
    }

    fun clearPlayed() {
        check(!playedFile.exists() || playedFile.delete())
    }

    private val feedbackFile get() = File(root, "feedback.json")
    private var ledger: FeedbackLedger? = null

    @Synchronized fun loadFeedback(): FeedbackLedger {
        ledger?.let { return it }
        val result = if (!feedbackFile.exists()) FeedbackLedger() else {
            require(feedbackFile.length() in 1..8388608L)
            FeedbackLedger.decode(feedbackFile.readBytes())
        }
        ledger = result
        return result
    }

    @Synchronized fun updateFeedback(update: (FeedbackLedger) -> FeedbackLedger): FeedbackLedger {
        val current = loadFeedback()
        val next = update(current)
        if (next !== current) {
            check(root.isDirectory || root.mkdirs())
            write(feedbackFile, next.encode(), 8388608)
            ledger = next
        }
        return next
    }

    private val unfinished get() = File(root, "manual-v1.json")

    /** The atomic song directory is the completion marker, even after a crash before bookkeeping. */
    fun manualQueue(completed: Set<String>, adding: List<Track> = emptyList()): List<Track> {
        val previous = if (unfinished.exists()) {
            require(unfinished.length() in 1..8388608L)
            Pins.decode(unfinished.readText()).map {
                require(it.kind == Kind.Track)
                it.track()
            }
        } else emptyList()
        val remaining = (previous.asSequence() + adding.asSequence()).filterNot { it.id in completed }
            .distinctBy { it.id }.toList()
        require(remaining.size <= 10000)
        remaining.forEach { identifier(it.id) }
        if (remaining.isEmpty()) discardManualQueue()
        else if (remaining != previous) {
            val data = Pins.encode(remaining.map { it.pin() }).toByteArray()
            check(root.isDirectory || root.mkdirs())
            write(unfinished, data, 8388608)
        }
        return remaining
    }

    fun discardManualQueue() {
        check(!unfinished.exists() || unfinished.delete())
    }

    private val indexFile get() = File(root, "collections.json")
    fun loadIndex(): DownloadIndex {
        if (!indexFile.exists()) return DownloadIndex()
        require(indexFile.length() in 1..8388608L)
        return DownloadIndex.decode(indexFile.readBytes())
    }

    fun saveIndex(index: DownloadIndex) {
        check(root.isDirectory || root.mkdirs())
        write(indexFile, index.encode(), 8388608)
    }

    fun remove(song: SavedTrack) {
        val folder = requireNotNull(song.file.parentFile)
        require(folder.parentFile == root && folder.name.startsWith("song-") && song.file.name == "audio")
        check(folder.deleteRecursively())
    }

    // Only generated device-list UUIDs become file names. Keep the last 16 successful lookups.
    private fun matchesFile(list: DeviceList) = File(root, "matches-" + list.id + ".json")

    @Synchronized
    fun rememberMatches(list: DeviceList, songs: List<Track>) {
        val file = matchesFile(list)
        if (songs.isEmpty()) { file.delete(); return }
        val ids = songs.map { identifier(it.id) }
        require(ids.size <= 10000 && ids.distinct().size == ids.size)
        val data = JSONObject().put("list", DeviceList.encode(listOf(list))).put("ids", JSONArray(ids))
        check(root.isDirectory || root.mkdirs())
        write(file, data.toString().toByteArray(), 1048576)
        root.listFiles().orEmpty().filter { it != file && it.isFile && it.name.startsWith("matches-") }
            .sortedByDescending { it.lastModified() }.drop(15).forEach { it.delete() }
    }

    fun matches(list: DeviceList): List<String> = runCatching {
        val file = matchesFile(list)
        require(file.length() in 1..1048576L)
        val data = JSONObject(file.readText())
        val cached = DeviceList.decode(data.getString("list")).single()
        require(cached.id == list.id && cached.rules == list.rules)
        val ids = data.getJSONArray("ids")
        require(ids.length() in 1..10000)
        List(ids.length()) { identifier(ids.get(it) as String) }.also { require(it.distinct().size == it.size) }
    }.getOrDefault(emptyList())

    @Synchronized fun clear() {
        ledger = null
        if (root.exists()) check(root.deleteRecursively())
    }
    fun discardPartial() {
        root.listFiles()?.filter { it.name.startsWith(".saving-") }?.forEach { it.deleteRecursively() }
    }
}
