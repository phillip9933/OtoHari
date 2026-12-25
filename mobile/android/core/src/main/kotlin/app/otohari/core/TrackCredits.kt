package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

enum class CreditRole(val label: String) {
    Performer("Performer"),
    Vocals("Vocals"),
    Instrument("Instrument"),
    Producer("Producer"),
    Engineer("Engineer"),
    Mixing("Mixing"),
    Mastering("Mastering"),
    Composer("Composer"),
    Lyricist("Lyricist"),
    Label("Label"),
    Other("Other");

    companion object {
        fun parse(raw: String?): CreditRole {
            val normalized = raw?.trim()?.lowercase()?.replace('_', ' ')?.replace('-', ' ')
                ?.replace(Regex("\\s+"), " ").orEmpty()
            if (normalized.isEmpty()) return Other
            return when {
                normalized in setOf("vocals", "vocal", "vocalist", "singer", "choir", "lead vocals", "backing vocals") ||
                    "vocal" in normalized || "sing" in normalized -> Vocals
                normalized in setOf("mixing", "mix", "mixer", "mixed by", "mix engineer", "re-recording mixer") ||
                    "mixing" in normalized || normalized.startsWith("mix ") -> Mixing
                normalized in setOf("mastering", "master", "mastered by", "mastering engineer") ||
                    "mastering" in normalized -> Mastering
                normalized in setOf("producer", "produced by", "co producer", "executive producer", "production") ||
                    "produc" in normalized -> Producer
                normalized in setOf("engineer", "recording", "recording engineer", "audio engineer", "sound engineer", "assistant engineer", "tracking") ||
                    "engineer" in normalized -> Engineer
                normalized in setOf("composer", "composed by", "music", "music by", "arranger", "arrangement", "orchestrator") ||
                    "compos" in normalized || "arrang" in normalized -> Composer
                normalized in setOf("lyricist", "lyrics", "lyrics by", "writer", "songwriter", "words", "librettist") ||
                    "lyric" in normalized || "songwriter" in normalized -> Lyricist
                normalized in setOf("label", "record label", "publisher", "imprint", "phonographic copyright") ||
                    "label" in normalized || "publish" in normalized -> Label
                normalized in setOf("instrument", "instrumentalist", "guitar", "bass", "drums", "percussion", "piano", "keys", "keyboard", "synthesizer", "synth", "violin", "viola", "cello", "saxophone", "sax", "trumpet", "flute", "strings", "brass", "woodwinds") ||
                    "guitar" in normalized || "drum" in normalized || "piano" in normalized || "keyboard" in normalized ||
                    "bass" in normalized || "violin" in normalized || "cello" in normalized || "instrument" in normalized -> Instrument
                normalized in setOf("performer", "performers", "artist", "featured", "featured artist", "guest", "soloist", "band", "ensemble") ||
                    "perform" in normalized -> Performer
                else -> Other
            }
        }
    }
}

data class CreditEntry(
    val name: String,
    val role: CreditRole,
    val detail: String? = null
)

data class BookletAsset(
    val id: String,
    val title: String,
    val mime: String,
    val bytes: Long? = null,
    val path: String
) {
    val isPdf: Boolean
        get() = mime.equals("application/pdf", ignoreCase = true) ||
            path.endsWith(".pdf", ignoreCase = true) ||
            title.endsWith(".pdf", ignoreCase = true)
}

data class TrackCreditsPayload(
    val credits: List<CreditEntry> = emptyList(),
    val linerNotes: String = "",
    val booklets: List<BookletAsset> = emptyList(),
    val label: String? = null,
    val catalogNumber: String? = null,
    val copyright: String? = null,
    val supported: Boolean = true
) {
    val isEmpty: Boolean
        get() = credits.isEmpty() &&
            linerNotes.isBlank() &&
            booklets.isEmpty() &&
            label.isNullOrBlank() &&
            catalogNumber.isNullOrBlank() &&
            copyright.isNullOrBlank()

    fun groupedByRole(): Map<CreditRole, List<CreditEntry>> {
        if (credits.isEmpty()) return emptyMap()
        val byRole = credits.groupBy { it.role }
        return buildMap {
            for (role in CreditRole.entries) {
                val entries = byRole[role]
                if (!entries.isNullOrEmpty()) put(role, entries)
            }
        }
    }

    companion object {
        val Empty = TrackCreditsPayload(supported = false)

        private fun JSONObject.cleanString(vararg keys: String): String? {
            for (key in keys) {
                val value = opt(key) as? String ?: continue
                val trimmed = value.trim()
                if (trimmed.isNotEmpty()) return trimmed
            }
            return null
        }

        private fun JSONObject.positiveLong(vararg keys: String): Long? {
            for (key in keys) {
                val value = opt(key) as? Number ?: continue
                val parsed = value.toLong()
                if (parsed > 0L) return parsed
            }
            return null
        }

        private fun parseDetail(row: JSONObject, rawRole: String?, role: CreditRole): String? {
            val explicit = row.cleanString("detail", "role_detail", "instrument", "credit", "note", "description")
            if (explicit != null) return explicit
            val attrs = row.optJSONArray("attributes")
            if (attrs != null && attrs.length() > 0) {
                val joined = (0 until attrs.length())
                    .mapNotNull { (attrs.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty) }
                    .joinToString(", ")
                if (joined.isNotEmpty()) return joined
            }
            val cleanRaw = rawRole?.trim()?.takeIf(String::isNotEmpty) ?: return null
            if (!cleanRaw.equals(role.label, ignoreCase = true) &&
                !cleanRaw.equals(role.name, ignoreCase = true) &&
                role != CreditRole.Other
            ) {
                return cleanRaw
            }
            return if (role == CreditRole.Other && !cleanRaw.equals("other", ignoreCase = true)) cleanRaw else null
        }

        private fun addEntriesFromArray(
            array: JSONArray?,
            defaultRole: CreditRole?,
            out: MutableList<CreditEntry>
        ) {
            if (array == null) return
            for (i in 0 until array.length()) {
                when (val item = array.opt(i)) {
                    is String -> {
                        val name = item.trim()
                        if (name.isNotEmpty()) {
                            out += CreditEntry(name = name, role = defaultRole ?: CreditRole.Other)
                        }
                    }
                    is JSONObject -> {
                        val name = item.cleanString("name", "artist", "artist_name", "person", "credit_name")
                            ?: continue
                        val rawRole = item.cleanString("role", "type", "relation", "category")
                        val role = if (rawRole != null) CreditRole.parse(rawRole) else (defaultRole ?: CreditRole.Other)
                        val detail = parseDetail(item, rawRole, role)
                        out += CreditEntry(name = name, role = role, detail = detail)
                    }
                }
            }
        }

        private fun parseBooklet(row: JSONObject, index: Int, albumId: String?): BookletAsset? {
            val rawPath = row.cleanString("path", "url", "href", "download_path", "route")
            val rawId = row.cleanString("id", "booklet_id", "asset_id")
            val safeId = rawId?.takeIf { runCatching { identifier(it) }.isSuccess }
            val resolvedPath = rawPath ?: safeId?.let { id ->
                if (!albumId.isNullOrBlank() && runCatching { identifier(albumId) }.isSuccess) {
                    "library/albums/$albumId/booklets/$id"
                } else {
                    "library/booklets/$id"
                }
            } ?: return null
            if (bookletSegments(resolvedPath) == null) return null
            val id = rawId ?: "booklet-$index"
            val title = row.cleanString("title", "name", "filename", "label") ?: "Digital booklet"
            val mime = row.cleanString("mime", "mime_type", "content_type") ?: "application/pdf"
            val bytes = row.positiveLong("bytes", "size", "file_size_bytes", "length")
            return BookletAsset(id = id, title = title, mime = mime, bytes = bytes, path = resolvedPath)
        }

        fun parse(json: JSONObject, albumId: String? = null): TrackCreditsPayload {
            val entries = mutableListOf<CreditEntry>()
            val primaryCredits = json.opt("credits") ?: json.opt("entries") ?: json.opt("contributors") ?: json.opt("people")
            when (primaryCredits) {
                is JSONArray -> addEntriesFromArray(primaryCredits, null, entries)
                is JSONObject -> {
                    val keys = primaryCredits.keys()
                    while (keys.hasNext()) {
                        val roleKey = keys.next()
                        val role = CreditRole.parse(roleKey)
                        addEntriesFromArray(primaryCredits.optJSONArray(roleKey), role, entries)
                    }
                }
            }

            val roleKeys = mapOf(
                "performers" to CreditRole.Performer,
                "vocals" to CreditRole.Vocals,
                "instruments" to CreditRole.Instrument,
                "producers" to CreditRole.Producer,
                "engineers" to CreditRole.Engineer,
                "mixing" to CreditRole.Mixing,
                "mastering" to CreditRole.Mastering,
                "composers" to CreditRole.Composer,
                "lyricists" to CreditRole.Lyricist,
                "labels" to CreditRole.Label
            )
            for ((key, role) in roleKeys) {
                addEntriesFromArray(json.optJSONArray(key), role, entries)
            }

            val distinctCredits = entries.distinctBy {
                Triple(it.name.lowercase(), it.role, it.detail?.lowercase())
            }

            val booklets = mutableListOf<BookletAsset>()
            val bookletArray = json.optJSONArray("booklets")
                ?: json.optJSONArray("booklet_assets")
                ?: json.optJSONArray("assets")
                ?: json.optJSONArray("pdfs")
            if (bookletArray != null) {
                for (i in 0 until bookletArray.length()) {
                    bookletArray.optJSONObject(i)?.let { parseBooklet(it, i, albumId) }?.let { booklets += it }
                }
            } else {
                json.optJSONObject("booklet")?.let { parseBooklet(it, 0, albumId) }?.let { booklets += it }
            }
            val distinctBooklets = booklets.distinctBy { it.path }

            val linerNotes = json.cleanString("liner_notes", "linerNotes", "notes", "comment", "description").orEmpty()
            val label = json.cleanString("label", "record_label", "publisher")
            val catalogNumber = json.cleanString("catalog_number", "catalogNumber", "catno")
            val copyright = json.cleanString("copyright", "p_line", "c_line")

            return TrackCreditsPayload(
                credits = distinctCredits,
                linerNotes = linerNotes,
                booklets = distinctBooklets,
                label = label,
                catalogNumber = catalogNumber,
                copyright = copyright,
                supported = true
            )
        }
    }
}

internal fun bookletSegments(path: String): List<String>? {
    val trimmed = path.trim()
    if (trimmed.isEmpty() || "://" in trimmed || '?' in trimmed || '#' in trimmed) return null
    val normalized = trimmed.trimStart('/')
        .removePrefix("api/v3/")
        .trimStart('/')
    if (normalized.isEmpty()) return null
    val segments = normalized.split('/')
    if (segments.any { seg -> runCatching { identifier(seg) }.isFailure }) return null
    return segments
}

private fun ByteArray.looksLikePdf(): Boolean =
    size >= 5 && this[0] == '%'.code.toByte() && this[1] == 'P'.code.toByte() &&
        this[2] == 'D'.code.toByte() && this[3] == 'F'.code.toByte() && this[4] == '-'.code.toByte()

suspend fun DroppedNeedle.Session.trackCredits(track: Track): TrackCreditsPayload {
    if (offlineOnly) return TrackCreditsPayload.Empty
    val trackId = runCatching { identifier(track.id) }.getOrNull() ?: return TrackCreditsPayload.Empty
    suspend fun fetchPath(segments: List<String>): TrackCreditsPayload? {
        val reply = try {
            mutate("GET", segments)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionExpired) {
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            return null
        }
        if (reply.status != 200) return null
        return try {
            TrackCreditsPayload.parse(reply.json(), track.albumId)
        } catch (_: Exception) {
            null
        }
    }
    fetchPath(listOf("library", "tracks", trackId, "credits"))?.let { return it }
    val albumId = track.albumId.takeIf { it.isNotBlank() }?.let { runCatching { identifier(it) }.getOrNull() }
    if (albumId != null) {
        fetchPath(listOf("library", "albums", albumId, "credits"))?.let { return it }
    }
    return TrackCreditsPayload.Empty
}

suspend fun DroppedNeedle.Session.downloadBooklet(asset: BookletAsset): ByteArray {
    requireStreaming()
    val segments = bookletSegments(asset.path) ?: throw IOException("Invalid booklet path")
    val reply = mutate("GET", segments)
    if (reply.status != 200 || reply.bytes.isEmpty()) {
        throw IOException("Couldn’t download booklet (${reply.status})")
    }
    if (asset.isPdf && !reply.bytes.looksLikePdf()) {
        throw IOException("Booklet is not a valid PDF document")
    }
    return reply.bytes
}
