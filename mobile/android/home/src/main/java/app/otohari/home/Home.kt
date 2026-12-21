package app.otohari.home

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import app.otohari.core.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keep one instance for the signed-in screen tree, including non-Home pin buttons. */
class HomeModel(private val prefs: SharedPreferences, private val phone: Boolean = false) {
    private var key by mutableStateOf<String?>(null)
    val storageKey get() = key
    val canEdit get() = key != null
    private enum class Archive { Pins, Mixes, Smart }
    private var unreadable by mutableStateOf(emptySet<Archive>())
    val canPin get() = canEdit && Archive.Pins !in unreadable
    val canSaveMixes get() = canEdit && Archive.Mixes !in unreadable
    val canSaveSmart get() = canEdit && Archive.Smart !in unreadable
    internal var defaults by mutableStateOf<BoardDefaults?>(null)
        private set
    var layout by mutableStateOf(HomeLayout.restore())
        private set

    var searches by mutableStateOf(RecentSearches())
        private set

    fun rememberSearch(term: String, category: Destination, scope: ArtistScope = ArtistScope.All) {
        val owner = key ?: return
        val hint = SearchHint.create(term, category, scope) ?: return
        searches = searches.adding(hint)
        prefs.edit { putString("$owner.searches.v1", searches.encode()) }
    }

    fun clearSearches() {
        val owner = key ?: return
        searches = RecentSearches()
        prefs.edit { remove("$owner.searches.v1") }
    }

    var displays by mutableStateOf<Map<String, ShelfDisplay>>(emptyMap())
        private set

    var filters by mutableStateOf<List<FilteredSection>>(emptyList())
        private set
    var filtersAvailable by mutableStateOf(false)
        private set

    fun saveFilters(next: List<FilteredSection>): Boolean {
        val owner = key ?: return false
        if (!filtersAvailable) return false
        if (next == filters) return true
        val data = runCatching { FilteredSection.encode(next) }.getOrNull() ?: return false
        // Older installs inferred the phone layout from the presence of a
        // Library filter. Pin that choice when crossing the zero-filter boundary.
        val changedMode = filters.any { it.library != null } != next.any { it.library != null }
        prefs.edit {
            if (phone && changedMode && !prefs.contains("$owner.library.links") &&
                (library.linksByDefault || library.usesDefaultLayout)) {
                putString("$owner.library.order", library.order)
                putBoolean("$owner.library.links", library.linksByDefault)
            }
            putString("$owner.filters", data)
        }
        filters = next
        return true
    }

    var library by mutableStateOf(if (phone) LibraryLayout().forPhone(null, false) else LibraryLayout())
        private set

    internal fun saveLibrary(draft: LibraryLayout) {
        val owner = key ?: return
        if (draft.visible.isEmpty()) return
        prefs.edit {
            putString("$owner.library.order", draft.order)
            if (phone) putBoolean("$owner.library.links", draft.linksByDefault)
            for (block in LibraryBlock.entries) if (library.titles[block] != draft.titles[block]) {
                putString("$owner.title." + block.displayKey, draft.titles[block])
            }
            for (block in LibraryBlock.entries) if (library.displays[block] != draft.displays[block]) {
                putString("$owner.display." + block.displayKey, draft.displays[block]?.encode())
            }
        }
        library = draft
    }

    var discover by mutableStateOf(DiscoverLayout())
        private set

    internal fun saveDiscover(draft: DiscoverLayout) {
        val owner = key ?: return
        if (draft.visible.isEmpty()) return
        prefs.edit {
            putString("$owner.discover.order", draft.order)
            for (block in DiscoverBlock.entries) if (discover.titles[block] != draft.titles[block]) {
                putString("$owner.title." + block.displayKey, draft.titles[block])
            }
            for (block in DiscoverBlock.entries) if (discover.displays[block] != draft.displays[block]) {
                putString("$owner.display." + block.displayKey, draft.displays[block]?.encode())
            }
        }
        discover = draft
    }

    var importDismissed by mutableStateOf(false)
        private set

    fun dismissImport() {
        val owner = key ?: return
        importDismissed = true
        prefs.edit { putBoolean("$owner.dismissedImport", true) }
    }

    fun invalidateHistory() {
        checkedAt = -1L
        yearOffer = null
    }

    var dismissedYear by mutableIntStateOf(0)
        private set
    var yearOffer by mutableStateOf<YearSummary?>(null)
        private set
    private var checkedAt = -1L
    private var calendarKey = ""

    suspend fun checkYear(session: DroppedNeedle.Session, today: java.util.Calendar = java.util.GregorianCalendar()) {
        val owner = key ?: return
        val zone = java.util.TimeZone.getDefault().id
        val now = android.os.SystemClock.elapsedRealtime()
        val target = today.run {
            app.otohari.core.homeTicketYear(get(java.util.Calendar.YEAR), get(java.util.Calendar.MONTH) + 1,
                get(java.util.Calendar.DAY_OF_MONTH))
        }
        if (target == null || target <= dismissedYear) {
            yearOffer = null
            checkedAt = -1L
            return
        }
        val calendar = zone + target
        if (calendarKey == calendar && checkedAt >= 0 && now - checkedAt in 0 until 900000L) return
        yearOffer = null
        val latest = session.listeningYears(zone)?.firstOrNull { it.year == target && it.available }
        currentCoroutineContext().ensureActive()
        if (key != owner) return
        yearOffer = latest
        checkedAt = now
        calendarKey = calendar
    }

    fun dismissYear(year: Int) {
        val owner = key ?: return
        if (year != 0 && year !in (dismissedYear + 1)..9999) return
        checkedAt = -1L
        dismissedYear = year
        prefs.edit { putInt("$owner.dismissedYear", year) }
    }

    @android.annotation.SuppressLint("UseKtx") // edit(commit = true) drops the success flag needed before a network write.
    suspend fun saveYear(session: DroppedNeedle.Session, review: ListeningYear): Pin {
        val owner = checkNotNull(key)
        val year = review.summary.year
        val draftKey = "$owner.yearDraft.$year"
        val draft = prefs.getString(draftKey, null) ?: "Your Year $year [OH-" + java.util.UUID.randomUUID().toString().take(13) + "]"
        // The identifier must survive a process exit before DN acknowledges creation.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            check(prefs.edit().putString(draftKey, draft).commit())
        }
        val saved = session.saveYear(review, draft)
        prefs.edit { remove(draftKey) }
        return saved
    }

    fun forgetSession(session: DroppedNeedle.Session) {
        prefs.edit { remove("profile." + session.offlineScope) }
    }

    /** Re-read the phone's choices when an independent browser opens a shelf. */
    fun savedLayout(): HomeLayout = key?.let { readLayout(it) } ?: layout

    fun savedDiscover(): DiscoverLayout = key?.let(::readDiscover) ?: discover

    fun savedDisplays(): Map<String, ShelfDisplay> = key?.let { owner ->
        HomeShelf.entries.filter { it.explore?.chart == true }.mapNotNull { shelf ->
            ShelfDisplay.decode(prefs.getString("$owner.display." + shelf.key, null))?.let { shelf.key to it }
        }.toMap()
    } ?: displays

    private fun readDiscover(owner: String) = DiscoverLayout.restore(prefs.getString("$owner.discover.order", defaults?.discover?.order)) {
        prefs.getString("$owner.display." + it.displayKey, null)
    }.named(DiscoverBlock.entries.mapNotNull { block ->
        prefs.getString("$owner.title." + block.displayKey, null)?.let { block to it }
    }.toMap())

    fun savedFilters(): List<FilteredSection> = key?.let { readFilters(it).getOrNull().orEmpty() } ?: filters

    private fun readFilters(owner: String) = runCatching { FilteredSection.decode(prefs.getString("$owner.filters", null)) }

    // A newer archive must not prevent the player from connecting to its queue.
    // Keep the entire affected archive untouched, including entries we cannot decode.
    private fun readLayout(owner: String, unavailable: MutableSet<Archive>? = null): HomeLayout {
        fun <T> read(part: Archive, key: String, decode: (String) -> List<T>): List<T> = try {
            decode(prefs.getString(key, null) ?: "[]")
        } catch (_: Exception) {
            unavailable?.add(part)
            emptyList()
        }
        return HomeLayout.restore(
            read(Archive.Pins, owner, Pins::decode), prefs.getBoolean("$owner.recent", defaults == null),
            prefs.getString("$owner.shelves", null)?.let(HomeShelf::decode) ?: defaults?.home.orEmpty(),
            read(Archive.Mixes, "$owner.mixes", LibraryMix::decode),
            read(Archive.Smart, "$owner.smart", DeviceList::decode),
            HomeShelf.entries.mapNotNull { shelf ->
                prefs.getString("$owner.title." + shelf.key, null)?.let { shelf to it }
            }.toMap())
    }

    private fun newProfile(owner: String) = BoardDefaults.newProfile(owner, prefs::contains)

    /** A separate receipt also covers phones that already imported settings before pins were supported. */
    private var canRecoverPlaylists = false

    // Run separately from connect. A slow or missing WebView must never delay the
    // current Home layout, queue restoration or playback from a saved mix.
    suspend fun recoverPlaylistPins(session: DroppedNeedle.Session, read: suspend (EarlierPlaybackOwner) -> String?) {
        val owner = storageKey?.takeIf { canRecoverPlaylists && canPin } ?: return
        val receipt = "$owner.playlistPins18"
        val identity = session.earlierPlaybackOwner(owner) ?: return
        if (prefs.contains(receipt)) return
        try {
            val raw = read(identity)
            currentCoroutineContext().ensureActive()
            if (storageKey != owner || session.earlierPlaybackOwner(owner) !== identity || prefs.contains(receipt)) return
            if (raw == null) {
                prefs.edit { putBoolean(receipt, true) }
                return
            }
            // Read after the WebView returns. Never overwrite newer edits or an unreadable archive.
            val unreadable = mutableSetOf<Archive>()
            val before = readLayout(owner, unreadable)
            if (Archive.Pins in unreadable) return
            val next = EarlierPins.review(raw, before, allowSmart = Archive.Smart !in unreadable).addingPlaylistsTo(before)
            prefs.edit {
                if (next.smart != before.smart) putString("$owner.smart", DeviceList.encode(next.smart))
                if (next.pins != before.pins) putString(owner, Pins.encode(next.pins))
                putBoolean(receipt, true)
            }
            layout = next
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            // A missing WebView or unreadable source should neither block sign-in nor consume the attempt.
        }
    }

    suspend fun connect(session: DroppedNeedle.Session, rememberedPhone: Boolean = false): ListenerProfile? {
        if (canEdit) return null
        val lookup = if (rememberedPhone) "profile." + session.offlineScope else null
        val profile = resolveProfile(
            fetch = session::homeKey, cached = { lookup?.let { prefs.getString(it, null) } }
        )
        currentCoroutineContext().ensureActive()
        session.onProfileRestored(profile)
        val owner = profile.key
        if (!profile.offline && newProfile(owner)) {
            val seed = session.boardDefaults()
            currentCoroutineContext().ensureActive()
            // An independent car browser may have connected or edited the layout during the read.
            if (seed != null && newProfile(owner)) prefs.edit { putString("$owner.boardDefaults", seed.encoded) }
        }
        defaults = BoardDefaults.decode(prefs.getString("$owner.boardDefaults", null))
        canRecoverPlaylists = rememberedPhone && !profile.offline
        if (lookup != null) prefs.edit { putString(lookup, owner) }
        searches = RecentSearches.decode(runCatching { prefs.getString("$owner.searches.v1", null) }.getOrNull())
        val unavailable = mutableSetOf<Archive>()
        layout = readLayout(owner, unavailable)
        unreadable = unavailable
        displays = ShelfDisplay.keys.mapNotNull { id ->
            ShelfDisplay.decode(prefs.getString("$owner.display.$id", null))?.let { id to it }
        }.toMap()
        // A newer archive must not block sign-in or be overwritten by a layout change.
        val sections = readFilters(owner)
        filtersAvailable = sections.isSuccess
        filters = sections.getOrNull().orEmpty()
        val restored = LibraryLayout.restore(prefs.getString("$owner.library.order", null)) {
            prefs.getString("$owner.display." + it.displayKey, null)
        }
        val links = if (phone && prefs.contains("$owner.library.links")) {
            runCatching { prefs.getBoolean("$owner.library.links", false) }.getOrNull()
        } else null
        val resolved = if (phone) restored.forPhone(links, filters.any { it.library != null }) else restored
        library = LibraryBlock.entries.fold(resolved) { layout, block ->
            val title = prefs.getString("$owner.title." + block.displayKey, null)
            if (title == null) layout else layout.renamed(block, title)
        }
        discover = readDiscover(owner)
        gallery = CollectionGallery.decode(prefs.getString("$owner.art", "[]") ?: "[]")
        importDismissed = prefs.getBoolean("$owner.dismissedImport", false)
        dismissedYear = prefs.getInt("$owner.dismissedYear", 0).takeIf { it in 1..9999 } ?: 0
        key = owner
        return profile
    }

    var gallery by mutableStateOf(CollectionGallery())
        private set

    fun refreshPlaylistTitles(picks: List<Pick>, requested: HomeLayout) {
        if (canPin) update(layout.refreshPlaylistTitles(picks, requested))
    }

    fun refreshDailyMixes(picks: List<Pick>, opened: Pin? = null) = update(layout.refreshDailyMixes(picks, opened))

    fun rememberArt(picks: List<Pick>, detail: Pin? = null, songs: List<Track> = emptyList(), mix: DailyMix? = null) {
        val owner = key ?: return
        val next = gallery.updating(picks, detail, songs, mix, layout.pins.mapTo(hashSetOf()) { it.key })
        if (gallery === next) return
        gallery = next
        prefs.edit { putString("$owner.art", next.encode()) }
    }

    private fun update(next: HomeLayout, styles: Map<String, ShelfDisplay> = displays) {
        val owner = key ?: return
        if (next === layout && styles == displays) return
        if ((!canPin && next.pins != layout.pins) || (!canSaveSmart && next.smart != layout.smart) ||
            (!canSaveMixes && next.mixes != layout.mixes)) return
        prefs.edit {
            if (layout.recent != next.recent) putBoolean("$owner.recent", next.recent)
            if (layout.shelves != next.shelves) {
                val previous = prefs.getString("$owner.shelves", "").orEmpty().split(',')
                putString("$owner.shelves", next.shelves.preservingUnknown(previous).joinToString(","))
            }
            for (id in ShelfDisplay.keys) if (styles[id] != displays[id]) {
                putString("$owner.display.$id", styles[id]?.encode())
            }
            for (shelf in HomeShelf.entries) if (layout.titles[shelf] != next.titles[shelf]) {
                putString("$owner.title." + shelf.key, next.titles[shelf])
            }
            if (layout.smart != next.smart) putString("$owner.smart", DeviceList.encode(next.smart))
            if (layout.mixes != next.mixes) putString("$owner.mixes", LibraryMix.encode(next.mixes))
            if (layout.pins != next.pins) putString(owner, Pins.encode(next.pins))
        }
        displays = styles
        layout = next
    }

    internal fun saveDraft(next: HomeLayout, styles: Map<String, ShelfDisplay>, restoreYear: Boolean) {
        update(next, styles)
        if (restoreYear) dismissYear(0)
    }

    fun reconcilePlaylist(pin: Pin, deleted: Boolean) = update(layout.reconcilePlaylist(pin, deleted))
    fun rememberBatch(pin: Pin, songs: List<Track>) = update(layout.rememberBatch(pin, songs))
    fun rememberMix(mix: LibraryMix, songs: List<Track>) = update(layout.rememberMix(mix, songs))
    fun saveSmart(list: DeviceList) = update(layout.saveSmart(list))
    fun removeSmart(list: DeviceList) = update(layout.removeSmart(list))
    fun saveMix(mix: LibraryMix) = update(layout.saveMix(mix))
    fun removeMix(mix: LibraryMix) = update(layout.removeMix(mix))
    fun toggle(pin: Pin) = update(layout.toggle(pin))

}

@Composable
fun rememberHome(session: DroppedNeedle.Session, phone: Boolean): HomeModel {
    val context = LocalContext.current.applicationContext
    return remember(session, phone) { HomeModel(context.getSharedPreferences("home", Context.MODE_PRIVATE), phone) }
}
