package app.otohari.core

import app.otohari.core.EarlierDownloads.Companion.earlierTrack
import org.json.JSONObject

/** Review only. No storage writes or URL imports. The current draft wins every collision. */
class EarlierPins private constructor(
    val pins: List<Pin>, val mixes: List<LibraryMix>, val smart: List<DeviceList>,
    val skipped: Int, val existing: Int
) {
    fun addingTo(draft: HomeLayout) = HomeLayout.restore(
        draft.pins + pins, draft.recent, draft.shelves, (draft.mixes + mixes).distinctBy { it.id },
        (draft.smart + smart).distinctBy { it.id }, draft.titles
    )

    val playlistPins get() = pins.filter { it.kind == Kind.Playlist || it.kind == Kind.Smart || it.kind == Kind.LocalSmart }

    // Startup takes all eligible pins once. Manual review can recover a single missed
    // playlist without bringing back other pins the listener deliberately removed.
    fun addingPlaylistsTo(draft: HomeLayout, only: Pin? = null): HomeLayout {
        val additions = playlistPins.filter { only == null || it.key == only.key }
        val local = additions.filter { it.kind == Kind.LocalSmart }.mapTo(hashSetOf()) { it.id }
        return HomeLayout.restore(draft.pins + additions, draft.recent, draft.shelves, draft.mixes,
            (draft.smart + smart.filter { it.id in local }).distinctBy { it.id }, draft.titles)
    }

    companion object {
        private fun JSONObject.field(key: String) = (opt(key) as? String)?.takeIf {
            it.isNotBlank() && it.length <= 1024 && it.none(Char::isISOControl)
        }
        private fun JSONObject.required(key: String) = requireNotNull(field(key))

        // Index only this listener's local songs. A release group can have multiple editions.
        private class LibraryIDs {
            private val matches = mutableMapOf<Pair<Kind, String>, String>()
            private fun add(kind: Kind, mbid: String?, id: String?) {
                if (mbid == null || id.isNullOrBlank() || id.length > 1024 || id.any(Char::isISOControl) ||
                    runCatching { identifier(id) }.isFailure) return
                val key = kind to mbid.lowercase()
                val previous = matches[key]
                matches[key] = if (previous == null || previous == id) id else ""
            }

            fun add(track: Track) {
                add(Kind.Album, track.seed?.album, track.albumId)
                add(Kind.Artist, track.seed?.artist, track.artistId)
            }

            fun resolve(kind: Kind, catalog: String) = matches[kind to catalog]?.takeIf { it.isNotEmpty() }
        }

        fun review(raw: String, draft: HomeLayout, allowSmart: Boolean = true,
                   downloads: List<Track> = emptyList()): EarlierPins {
            require(raw.length <= 2_097_152)
            val source = JSONObject(raw)
            val rows = source.getJSONArray("pins")
            val definitions = source.getJSONArray("mixes")
            val plans = source.optJSONObject("lastTracks")
            val known = draft.mixes.associateByTo(mutableMapOf()) { it.id }
            val lists = draft.smart.associateByTo(mutableMapOf()) { it.id }
            val smart = mutableListOf<DeviceList>()
            val seen = draft.pins.mapTo(hashSetOf()) { it.key }
            val mixes = mutableListOf<LibraryMix>()
            val pins = mutableListOf<Pin>()
            var skipped = 0
            var existing = 0
            // Resolve local smart pins only after the exact definitions have been accepted.
            source.optJSONArray("smartLists")?.let { entries ->
                repeat(entries.length()) { i ->
                    val list = if (allowSmart) runCatching { EarlierSmart.read(entries.getJSONObject(i)) }.getOrNull() else null
                    when {
                        list == null -> skipped++
                        list.id in lists -> existing++
                        else -> { lists[list.id] = list; smart += list }
                    }
                }
            }
            repeat(definitions.length()) { i ->
                val mix = runCatching { readMix(definitions.getJSONObject(i), plans) }.getOrNull()
                when {
                    mix == null -> skipped++
                    mix.id in known -> existing++
                    else -> { known[mix.id] = mix; mixes += mix }
                }
            }
            val library by lazy {
                LibraryIDs().also { index ->
                    downloads.forEach(index::add)
                    draft.pins.filter { it.kind == Kind.Track }.forEach { index.add(it.track()) }
                    // An earlier catalog pin may precede the only song that identifies
                    // its local edition. Match the songs this review actually accepts.
                    val tracks = draft.pins.mapTo(hashSetOf()) { it.key }
                    repeat(rows.length()) { i ->
                        val row = rows.optJSONObject(i) ?: return@repeat
                        if (row.opt("kind") != "track") return@repeat
                        val pin = runCatching { trackPin(row) }.getOrNull() ?: return@repeat
                        if (tracks.add(pin.key)) index.add(pin.track())
                    }
                }
            }
            repeat(rows.length()) { i ->
                val pin = runCatching { readPin(rows.getJSONObject(i), known, lists, plans) { library } }.getOrNull()
                when {
                    pin == null -> skipped++
                    !seen.add(pin.key) -> existing++
                    else -> pins += pin
                }
            }
            return EarlierPins(pins, mixes, smart, skipped, existing)
        }

        private fun readMix(row: JSONObject, plans: JSONObject?): LibraryMix {
            val id = row.required("id")
            require(id.lowercase().matches(mbid))
            val mode = when (row.required("mode")) {
                "artists" -> MixMode.Artists
                "albums" -> MixMode.Albums
                else -> error("Unknown mix")
            }
            val seeds = row.getJSONArray("seeds")
            require(seeds.length() in 1..8)
            val items = List(seeds.length()) { i ->
                val seed = seeds.getJSONObject(i)
                MixSeed(seed.required("id").lowercase(), seed.required("title"),
                    seed.get("artist") as String, (seed.get("artistMbid") as String).lowercase())
            }
            val plan = plans?.optJSONArray("[\"mix\",\"\",\"$id\"]")
            val tracks = linkedSetOf<String>()
            if (plan != null) for (i in 0 until plan.length()) {
                val file = plan.optJSONObject(i)?.field("id") ?: continue
                if (runCatching { identifier(file) }.isSuccess) tracks += file
                if (tracks.size == 25) break
            }
            return LibraryMix(row.required("title"), mode, items, id.lowercase(), tracks.toList())
        }

        private fun trackPin(row: JSONObject): Pin {
            val id = row.required("id")
            val track = if (row.has("track")) row.getJSONObject("track") else JSONObject()
            require(!track.has("id") || track.field("id") == id)
            track.put("title", row.required("title")).putOpt("artist", row.field("artist")).putOpt("album", row.field("album"))
                .putOpt("albumId", row.field("localId")).putOpt("releaseGroupMbid", row.field("mbid"))
            return track.earlierTrack(identifier(id)).pin()
        }

        private fun readPin(row: JSONObject, mixes: Map<String, LibraryMix>, lists: Map<String, DeviceList>,
                            plans: JSONObject?, library: () -> LibraryIDs): Pin? {
            val id = row.required("id")
            val title = row.required("title")
            val artist = row.field("artist").orEmpty()
            return when (val type = row.required("kind")) {
                "artist", "album" -> {
                    // id can be a catalog MBID or a display name, not a DN library key.
                    val kind = if (type == "artist") Kind.Artist else Kind.Album
                    val catalog = row.field("mbid")?.lowercase()
                    val local = if (!row.isNull("localId")) identifier(row.required("localId")) else {
                        if (catalog == null || !catalog.matches(mbid) || !id.equals(catalog, ignoreCase = true)) return null
                        // A missing or ambiguous edition can still open its original catalog page.
                        library().resolve(kind, catalog) ?: return Pin(
                            if (kind == Kind.Artist) Kind.CatalogArtist else Kind.CatalogAlbum, catalog, title, artist)
                    }
                    val seed = JSONObject().put("musicbrainz_id", catalog).collectionSeed(kind)
                    Pin(kind, local, title, artist, seed = seed)
                }
                "track" -> trackPin(row)
                "genre" -> Pin(Kind.Genre, id, title)
                "playlist" -> Pin(Kind.Playlist, identifier(id), title)
                "dn-smart" -> Pin(Kind.Smart, identifier(id), title)
                "smart" -> lists[id.removePrefix("smart-").lowercase()]?.pin
                "mix" -> mixes[id.lowercase()]?.pin
                "station" -> {
                    val seed = row.required("stationType")
                    val station = JSONObject().put("radio_seed_type", seed)
                        .put("radio_seed_id", id).put("title", title).stationPin() ?: return null
                    // Match JSON.stringify, including quoted genre names and literal slashes.
                    val key = "[\"station\",\"$seed\",\"" + id.replace("\\", "\\\\").replace("\"", "\\\"") + "\"]"
                    val batch = plans?.optJSONArray(key) ?: return station
                    station.withBatch((0 until batch.length()).asSequence().mapNotNull { batch.optJSONObject(it)?.field("id") })
                }
                else -> null
            }
        }
    }
}
