package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** The registry is a one-time suggestion for a new local profile, never a synced layout. */
class BoardDefaults private constructor(val home: List<HomeShelf>, val discover: DiscoverLayout,
                                        internal val legacyRefresh: Boolean = false,
                                        internal val loungeEligible: Boolean = false) {
    val encoded get() = "1|" + home.joinToString(",") { it.key } + "|" + discover.order

    companion object {
        fun newProfile(owner: String, contains: (String) -> Boolean): Boolean =
            !contains("$owner.boardDefaults") && !contains(owner) &&
                listOf("shelves", "recent", "filters", "mixes", "smart", "discover.order", "library.order").none {
                    contains("$owner.$it")
                } && ShelfDisplay.keys.none { contains("$owner.display.$it") || contains("$owner.title.$it") }

        fun decode(value: String?): BoardDefaults? {
            if (value == null || value.length > 4096) return null
            val fields = value.split('|')
            if (fields.size != 3 || fields[0] != "1") return null
            val rows = HomeShelf.decode(fields[1])
            if (rows.isEmpty()) return null
            return BoardDefaults(rows, DiscoverLayout.restore(fields[2])).takeIf { it.encoded == value }
        }

        internal fun from(document: JSONObject): BoardDefaults? {
            val pages = document.optJSONObject("pages") ?: return null
            fun page(name: String): Map<String, Boolean>? {
                val rows = pages.optJSONArray(name) ?: return null
                if (rows.length() > 256) return null
                val result = mutableMapOf<String, Boolean>()
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: return null
                    val key = row.opt("key") as? String ?: return null
                    val enabled = row.opt("enabled") as? Boolean ?: return null
                    if (listOf("available", "turned_off").any { row.has(it) && row.opt(it) !is Boolean }) return null
                    if (key in result) return null
                    result[key] = enabled && row.opt("available") != false && row.opt("turned_off") != true
                }
                return result
            }
            val registry = page("discover") ?: return null
            val library = if (pages.has("home")) page("home") ?: return null else emptyMap()
            val modern = "weekly_set" in registry
            if (!modern && "top_picks" !in registry && "discover_queue" !in registry) return null

            val shelves = buildList {
                if (library["recently_added"] != false) add(HomeShelf.Added)
                if (library["recently_played"] != false) add(HomeShelf.Listens)
                if (modern && registry["weekly_set"] == true) add(HomeShelf.Week)
                if (!modern && registry["top_picks"] == true) add(HomeShelf.TopPicks)
                if (isEmpty()) add(HomeShelf.Tracks)
            }
            val blocks = buildList {
                if (modern) {
                    if (registry["weekly_set"] == true) add(DiscoverBlock.Later)
                    if (registry["sound_bench"] == true) add(DiscoverBlock.ByEar)
                    add(DiscoverBlock.Taste)
                }
                add(DiscoverBlock.Charts)
                add(DiscoverBlock.Year)
                add(DiscoverBlock.Requests)
                if (modern) {
                    add(DiscoverBlock.Settings)
                    if (registry["weekly_set"] == true) add(DiscoverBlock.WeekPreview)
                    for (block in listOf(DiscoverBlock.Releases, DiscoverBlock.Gaps, DiscoverBlock.Albums,
                        DiscoverBlock.Mixes, DiscoverBlock.Stations)) if (registry[block.key] == true) add(block)
                } else {
                    if (registry["top_picks"] == true) add(DiscoverBlock.TopPicks)
                    if (registry["because_you_listen_to"] == true) add(DiscoverBlock.Because)
                    if (registry["fresh_releases"] == true) add(DiscoverBlock.Fresh)
                    else if (registry["new_from_followed"] == true) add(DiscoverBlock.NewFollowed)
                }
                if (registry["genre_list"] == true) add(DiscoverBlock.Genres)
            }
            return BoardDefaults(shelves, DiscoverLayout.restore(blocks.joinToString(",") { it.key }), legacyRefresh = !modern,
                loungeEligible = registry["top_picks"] == true && registry["listeners_like_you"] != false)
        }
    }
}

suspend fun DroppedNeedle.Session.boardDefaults(): BoardDefaults? {
    if (offlineOnly) return null
    return try {
        withTimeoutOrNull(2500) { sectionRegistry()?.let { BoardDefaults.from(it) } }
    } catch (e: CancellationException) { throw e }
      catch (e: SessionExpired) { throw e }
      catch (_: Exception) { null }
}

// Only diagnose a missing section after the server has finished building Home.
// DN 3.5 moved Home out of section-prefs. A visible built-in wins over hidden
// even when an older or inherited layout lists the widget in both places.
internal suspend fun DroppedNeedle.Session.missingHistoryNote(): InterfaceLabel {
    if (offlineOnly) return InterfaceLabel.HistoryNoRecent
    val key = "recently_played"
    return try {
        withTimeoutOrNull(2500) {
            val pages = sectionRegistry()?.optJSONObject("pages") ?: return@withTimeoutOrNull null
            val legacy = pages.has("home")
            val rows = pages.optJSONArray(if (legacy) "home" else "discover") ?: return@withTimeoutOrNull null
            val entries = rows.objects()
            if (entries.size != rows.length() || entries.any { it.opt("key") !is String || it.opt("enabled") !is Boolean })
                return@withTimeoutOrNull null
            if (legacy) {
                val row = entries.singleOrNull { it.opt("key") == key }
                return@withTimeoutOrNull InterfaceLabel.HistoryDisabled.takeIf { row?.opt("enabled") == false }
            }
            if (offlineOnly) return@withTimeoutOrNull null
            val page = sectionRegistry(homeLayout = true) ?: return@withTimeoutOrNull null
            if (page.opt("page") != "home") return@withTimeoutOrNull null
            val doc = page.optJSONObject("document") ?: return@withTimeoutOrNull null
            val items = doc.optJSONArray("items") ?: return@withTimeoutOrNull null
            val hidden = doc.optJSONArray("hidden") ?: return@withTimeoutOrNull null
            val visible = items.objects()
            if (visible.size != items.length() || (0 until hidden.length()).any { hidden.opt(it) !is String })
                return@withTimeoutOrNull null
            InterfaceLabel.HistoryHidden.takeIf {
                doc.opt("version") == 1 && (0 until hidden.length()).any { hidden.opt(it) == key } &&
                    visible.all { item ->
                        val kind = item.opt("kind")
                        val widget = item.opt("widget")
                        kind is String && (kind != "builtin" || widget is String && widget != key)
                    }
            }
        } ?: InterfaceLabel.HistoryNoRecent
    } catch (e: CancellationException) { throw e }
      catch (e: SessionExpired) { throw e }
      catch (_: Exception) { InterfaceLabel.HistoryNoRecent }
}

// Only a direct Refresh gesture may trigger the DN 3.1 background rebuild.
// Check the live registry. A saved layout can outlive a server upgrade.
suspend fun DroppedNeedle.Session.requestDiscoverRefresh(): Boolean {
    if (boardDefaults()?.legacyRefresh != true || offlineOnly) return false
    val reply = mutate("POST", listOf("discover", "refresh"))
    if (reply.status != 202 || reply.json().optString("status") != "ok") throw java.io.IOException()
    return true
}
