package app.otohari.core

/** Device-local Home for one DN profile. Only the renderer chooses input, sizes and focus. */
class HomeLayout private constructor(val pins: List<Pin>, val recent: Boolean, val shelves: List<HomeShelf>,
                                     val mixes: List<LibraryMix>, val smart: List<DeviceList>,
                                     val titles: Map<HomeShelf, String>) {
    fun title(shelf: HomeShelf) = titles[shelf] ?: shelf.title
    fun title(shelf: HomeShelf, language: AppLanguage) = titles[shelf] ?: shelf.label(language)

    fun named(names: Map<HomeShelf, String>) = restore(pins, recent, shelves, mixes, smart, names)
    fun renamed(shelf: HomeShelf, value: String): HomeLayout {
        val name = cleanTitle(value)
        return named(if (name == null) titles - shelf else titles + (shelf to name))
    }

    private val keys = pins.mapTo(hashSetOf()) { it.key }
    operator fun contains(pin: Pin) = pin.key in keys

    // A station or a saved Mix Builder recipe plays one finite batch. Daily mixes
    // still open the Discover detail view. Freeze the recipe before waiting for DN.
    fun playbackPlan(pin: Pin): PinnedPlan? {
        val saved = pins.firstOrNull { it.key == pin.key } ?: return null
        return when (saved.kind) {
            Kind.Radio -> PinnedPlan(saved, null)
            Kind.CustomMix -> mixes.singleOrNull { it.pin.key == saved.key }?.let { PinnedPlan(saved, it) }
            else -> null
        }
    }

    @ConsistentCopyVisibility
    data class PinnedPlan internal constructor(val pin: Pin, val mix: LibraryMix?) {
        suspend fun load(session: DroppedNeedle.Session): List<Track> =
            if (mix == null && pin.kind == Kind.Radio) session.openRadio(pin, pin.lastBatch)
            else if (mix == null) session.open(pin).tracks
            else session.buildMix(mix)
    }

    fun toggle(pin: Pin) = HomeLayout(
        if (pin in this) pins.filterNot { it.key == pin.key } else pins + pin, recent, shelves, mixes, smart, titles
    )

    /** Preserve pin positions and never insert a playlist that was not already pinned. */
    fun reconcilePlaylist(pin: Pin, deleted: Boolean): HomeLayout {
        if (pin.kind !in setOf(Kind.Playlist, Kind.Smart) || pin !in this) return this
        return HomeLayout(pins.mapNotNull { if (it.key == pin.key) pin.takeUnless { deleted } else it }, recent, shelves, mixes, smart, titles)
    }

    // Only update names of pins that still match the snapshot taken before the request.
    fun refreshPlaylistTitles(picks: List<Pick>, requested: HomeLayout): HomeLayout {
        if (picks.isEmpty() || pins.none { it.kind == Kind.Playlist || it.kind == Kind.Smart }) return this
        val previous = requested.pins.associateBy { it.key }
        val summaries = picks.filter { it.pin.kind == Kind.Playlist || it.pin.kind == Kind.Smart }.groupBy { it.pin.key }
        val updated = pins.map { pin ->
            val title = summaries[pin.key]?.singleOrNull()?.pin?.title
            if (title.isNullOrBlank() || title == pin.title || title.any { it.isISOControl() } ||
                previous[pin.key] != pin) pin else pin.copy(title = title)
        }
        return if (updated == pins) this else HomeLayout(updated, recent, shelves, mixes, smart, titles)
    }

    /** DN reuses a slot on a new day. Never remove a pin just because a slot is absent. */
    fun refreshDailyMixes(picks: List<Pick>, opened: Pin? = null): HomeLayout {
        if (pins.none { it.kind == Kind.Mix }) return this
        val current = picks.asSequence().map { it.pin }.filter { it.kind == Kind.Mix }.associateBy { it.key }
        val updated = pins.map { pin ->
            val replacement = opened?.takeIf { it.key == pin.key } ?: current[pin.key]
            // A reused slot must never label yesterday's batch as a different mix.
            if (pin.kind != Kind.Mix || replacement == null) pin
            else if (replacement.title == pin.title) replacement.copy(lastBatch = pin.lastBatch)
            else replacement
        }
        return if (pins == updated) this else HomeLayout(updated, recent, shelves, mixes, smart, titles)
    }

    // Resolve from the current listener's live pins, never from a stale navigation entry.
    fun savedBatch(pin: Pin, downloads: DownloadIndex? = null): List<String> {
        // Kept playlists have their own ordered snapshot. A pin is only a shortcut.
        if (pin.kind == Kind.Playlist || pin.kind == Kind.Smart) {
            val key = DownloadCollection.from(pin)?.key ?: return emptyList()
            if (downloads == null || downloads.policy.sources.none { it.key == key }) return emptyList()
            return downloads.members[key].orEmpty().filterNot(downloads::excludes)
        }
        if (pin.kind != Kind.Mix && pin.kind != Kind.Radio) return emptyList()
        return pins.firstOrNull { it.key == pin.key && (pin.kind != Kind.Mix || it.title == pin.title) }
            ?.lastBatch.orEmpty()
    }

    fun rememberBatch(pin: Pin, songs: List<Track>): HomeLayout {
        if (pin.kind != Kind.Mix && pin.kind != Kind.Radio || songs.isEmpty()) return this
        val index = pins.indexOfFirst { it.key == pin.key && (it.kind != Kind.Mix || it.title == pin.title) }
        if (index < 0) return this
        val updated = pins[index].remembering(songs)
        if (updated == pins[index]) return this
        return HomeLayout(pins.toMutableList().apply { set(index, updated) }, recent, shelves, mixes, smart, titles)
    }

    fun move(pin: Pin, step: Int): HomeLayout {
        val from = pins.indexOfFirst { it.key == pin.key }
        val to = from + step
        if (from < 0 || to !in pins.indices || from == to) return this
        return HomeLayout(pins.toMutableList().apply { add(to, removeAt(from)) }, recent, shelves, mixes, smart, titles)
    }

    fun toggleRecent() = HomeLayout(pins, !recent, shelves, mixes, smart, titles)

    fun toggle(shelf: HomeShelf) = HomeLayout(pins, recent,
        if (shelf in shelves) shelves - shelf else shelves + shelf, mixes, smart, titles)

    fun move(shelf: HomeShelf, step: Int): HomeLayout {
        val from = shelves.indexOf(shelf)
        val to = from + step
        if (from < 0 || to !in shelves.indices || from == to) return this
        return HomeLayout(pins, recent, shelves.toMutableList().apply { add(to, removeAt(from)) }, mixes, smart, titles)
    }

    fun rememberMix(mix: LibraryMix, songs: List<Track>): HomeLayout {
        if (songs.isEmpty()) return this
        val saved = mixes.firstOrNull { it.id == mix.id && it.mode == mix.mode && it.seeds == mix.seeds } ?: return this
        val replacement = saved.copy(lastPlan = songs.map { it.id }.distinct().take(25))
        if (saved == replacement) return this
        return HomeLayout(pins, recent, shelves, mixes.map { if (it.id == saved.id) replacement else it }, smart, titles)
    }

    fun saveSmart(list: DeviceList): HomeLayout {
        val updated = if (smart.any { it.id == list.id }) smart.map { if (it.id == list.id) list else it } else smart + list
        return HomeLayout(pins.map { if (it.key == list.pin.key) list.pin else it }, recent, shelves, mixes, updated, titles)
    }

    fun removeSmart(list: DeviceList): HomeLayout {
        if (list !in smart) return this
        return HomeLayout(pins.filterNot { it.key == list.pin.key }, recent, shelves, mixes, smart - list, titles)
    }

    fun saveMix(definition: LibraryMix): HomeLayout {
        val previous = mixes.firstOrNull { it.id == definition.id && it.mode == definition.mode && it.seeds == definition.seeds }
        val mix = definition.copy(lastPlan = previous?.lastPlan.orEmpty())
        val updated = if (mixes.any { it.id == mix.id }) mixes.map { if (it.id == mix.id) mix else it } else mixes + mix
        return HomeLayout(pins.map { if (it.key == mix.pin.key) mix.pin else it }, recent, shelves, updated, smart, titles)
    }

    fun removeMix(mix: LibraryMix): HomeLayout {
        if (mix !in mixes) return this
        return HomeLayout(pins.filterNot { it.key == mix.pin.key }, recent, shelves, mixes - mix, smart, titles)
    }

    companion object {
        fun cleanTitle(raw: String?): String? {
            val name = raw?.trim()?.take(64)?.dropLastWhile { it.isHighSurrogate() }?.trimEnd()
            return name?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
        }

        fun restore(pins: List<Pin> = emptyList(), recent: Boolean = true, shelves: List<HomeShelf> = emptyList(),
                    mixes: List<LibraryMix> = emptyList(), smart: List<DeviceList> = emptyList(),
                    titles: Map<HomeShelf, String> = emptyMap()) =
            HomeLayout(pins.distinctBy { it.key }, recent, shelves.distinct(), mixes, smart,
                titles.mapNotNull { (shelf, raw) -> cleanTitle(raw)?.let { shelf to it } }.toMap())
    }
}

/** Resolve dynamic collections at open time. A mix pin contains its stable slot, never yesterday's queue. */
val Pin.directTrack: Track? get() = if (kind == Kind.Track) track() else null
val Track.albumPin: Pin? get() = albumId.takeIf { it.isNotBlank() }?.let {
    Pin(Kind.Album, it, album, artist, seed = seed)
}
