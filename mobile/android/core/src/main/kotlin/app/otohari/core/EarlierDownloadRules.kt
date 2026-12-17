package app.otohari.core

import kotlin.io.encoding.Base64
import org.json.JSONArray
import org.json.JSONObject

/** An immutable review, scoped to the live listener. Never starts background work on import. */
data class EarlierDownloadRules private constructor(
    private val owner: String, val sources: List<DownloadCollection>, val skipped: Int,
    private val limit: Int?, private val unmetered: Boolean?, private val waveforms: Boolean?,
    private val completeDownloads: Boolean?, private val quality: StreamQuality?, private val removed: Set<String>
) {
    val removalCount get() = removed.size

    fun merged(draft: DownloadPolicy): DownloadPolicy? {
        val combined = (draft.sources + sources).distinctBy { it.key }
        if (combined.size > 32) return null
        return draft.copy(sources = combined, limitMiB = limit ?: draft.limitMiB,
            completeDownloads = completeDownloads ?: draft.completeDownloads,
            unmetered = unmetered ?: draft.unmetered, waveforms = waveforms ?: draft.waveforms, quality = quality ?: draft.quality)
    }

    fun applying(index: DownloadIndex, downloaded: Set<String>) =
        index.copy(excludedDigests = index.excludedDigests + removed).allowing(downloaded)

    companion object {
        fun read(owner: String, preferences: Map<String, *>, filters: List<FilteredSection>): EarlierDownloadRules? {
            val removed = mutableSetOf<String>()
            for ((key, value) in preferences) if (key.startsWith("exclude.track.")) {
                val hash = key.removePrefix("exclude.track.")
                require(hash.length == 64 && hash.all { it in "0123456789abcdef" })
                if (value as Boolean) removed.add(hash)
            }
            val limit = preferences["downloadMiB"] as Int?
            require(limit == null || limit in DownloadPolicy.limits)
            val wifi = preferences["unmeteredOnly"] as Boolean?
            val complete = preferences["completeDownloads"] as Boolean?
            val waveforms = preferences["downloadWaveforms"] as Boolean?
            val quality = (preferences["downloadQuality"] as String?)?.let { raw ->
                val profile = JSONObject(raw)
                val codec = Codec.entries.single { it.name.lowercase() == profile.get("format") }
                StreamQuality(codec, profile.get("rate") as Int)
            }
            val legacy = preferences["autoDownload"] as String? ?: "off"
            val pins = JSONArray(preferences["offlinePins"] as String? ?: "[]")
            if (legacy == "off" && pins.length() == 0 && removed.isEmpty() &&
                limit == null && wifi == null && complete == null && waveforms == null && quality == null) return null
            val sources = linkedMapOf<String, DownloadCollection>()
            var skipped = 0
            fun add(decode: () -> DownloadCollection) {
                val source = try { decode() } catch (_: Exception) { skipped++; return }
                if (source.key !in sources) sources[source.key] = source
            }
            if (legacy != "off") add {
                when (legacy) {
                    "favorites" -> DownloadCollection(CollectionKind.Favorites)
                    "recent" -> DownloadCollection(CollectionKind.Recent)
                    else -> {
                        require(legacy.startsWith("playlist:") && legacy.length <= 351)
                        val encoded = legacy.substring(9)
                        val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
                        val bytes = codec.decode(encoded)
                        require(bytes.size in 1..256 && codec.encode(bytes) == encoded)
                        val id = bytes.decodeToString(throwOnInvalidSequence = true)
                        require(id.none(Char::isISOControl))
                        DownloadCollection(CollectionKind.Playlist, id, "DN playlist")
                    }
                }
            }
            for (i in 0 until pins.length()) add { pin(pins.getJSONObject(i), filters) }
            return EarlierDownloadRules(owner, sources.values.toList(), skipped, limit, wifi, waveforms, complete, quality, removed)
        }

        private fun pin(row: JSONObject, filters: List<FilteredSection>): DownloadCollection {
            val id = row.get("id") as String
            val name = row.get("name") as String
            val kind = row.get("kind") as String
            require(id.length in 1..256 && id.none(Char::isISOControl) && name.isNotBlank() && name.length <= 512)
            require(row.keys().asSequence().all { it in setOf("id", "kind", "name") ||
                kind == "filter" && it in setOf("filters", "group") })
            return when (kind) {
                "favorites", "recent" -> {
                    require(id == kind)
                    DownloadCollection(if (kind == "recent") CollectionKind.Recent else CollectionKind.Favorites)
                }
                "playlist" -> DownloadCollection(CollectionKind.Playlist, id, name)
                "artist" -> DownloadCollection(CollectionKind.Artist, id, name)
                "filter" -> {
                    require(id.startsWith("library-filter-"))
                    val section = filter(id, name, row.get("group") as String, row.getJSONObject("filters"))
                    val linked = filters.firstOrNull { it.id == section.id }
                    if (linked == null) DownloadCollection.from(section).copy(importedFilter = section)
                    else {
                        require(linked.copy(home = null, library = null) == section)
                        DownloadCollection.from(linked)
                    }
                }
                else -> error("Unknown collection")
            }
        }

        private fun filter(id: String, name: String, group: String, params: JSONObject): FilteredSection {
            val allowed = setOf("q", "sort", "order", "favorites", "rating", "rating_mode", "formats", "format_mode")
            val p = params.keys().asSequence().associateWith { key ->
                (params.get(key) as String).also { require(key in allowed && it.length <= 4096) }
            }
            val sort = p.getValue("sort")
            val descending = sort in setOf("date_added", "year", "album_count")
            require(p["order"] == (if (descending) "desc" else "asc"))
            require("favorites" !in p || p["favorites"] == "true")
            require(("rating" in p) == ("rating_mode" in p) && ("formats" in p) == ("format_mode" in p))
            val row = JSONObject().put("kind", group).put("name", name).put("sort", sort)
                .put("query", p["q"].orEmpty()).put("favorites", "favorites" in p)
            p["rating"]?.let {
                require(it.length == 1 && it[0] in '1'..'5')
                row.put("rating", it.toInt()).put("ratingMode", p.getValue("rating_mode"))
            }
            p["formats"]?.let {
                row.put("formats", JSONArray(it.split(','))).put("formatMode", p.getValue("format_mode"))
            }
            return SavedHomeFilters(null, null).decode(id, row)
        }
    }
}
