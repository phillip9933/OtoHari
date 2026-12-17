#if canImport(SwiftUI)
import Foundation
import SwiftUI
import CryptoKit
import OtoHariCore

/// One model for the signed-in screen tree, including pin controls outside Home.
@MainActor
public final class HomeModel: ObservableObject {
    @Published public private(set) var layout = HomeLayout()
    @Published private var storage: HomeStorage?
    public var storageKey: String? { storage?.key }
    public private(set) var playbackScope: Data?
    var initialBoards: BoardDefaults? { storage?.initialBoards }
    public var canEdit: Bool { storage != nil }
    public var canPin: Bool { storage?.canPin == true }
    public var canSaveMixes: Bool { storage?.canSaveMixes == true }
    public var canSaveSmart: Bool { storage?.canSaveSmart == true }
    public init() {}

    @Published public private(set) var searches = RecentSearches()
    public func rememberSearch(_ term: String, _ category: Destination, scope: ArtistScope = .all) {
        guard let storage, let hint = SearchHint(term, category, scope: scope) else { return }
        searches.add(hint)
        storage.saveSearches(searches)
    }

    public func clearSearches() {
        searches = RecentSearches()
        storage?.saveSearches(searches)
    }

    @Published public private(set) var filters = [FilteredSection]()
    @Published public private(set) var filtersAvailable = false
    public func saveFilters(_ next: [FilteredSection]) throws {
        guard next != filters else { return }
        guard let storage, filtersAvailable else { throw DNError.invalidResponse }
        try storage.saveFilters(next)
        filters = next
    }

    @Published public private(set) var library = LibraryLayout()
    /// A toolbar change is immediate. Layout editor changes stay in the draft until Save.
    public func togglePageGrid(_ page: LibraryBlock) {
        guard canEdit, page != .genres, LibraryPages.categories.contains(page) else { return }
        var draft = library
        draft.pages[page].grid.toggle()
        saveLibrary(draft)
    }

    public func setPageCompact(_ page: LibraryBlock, compact: Bool) {
        guard canEdit, LibraryPages.categories.contains(page) else { return }
        var draft = library
        draft.pages[page].density = compact ? .compact : .normal
        saveLibrary(draft)
    }

    public func setPageColumns(_ page: LibraryBlock, count: Int) {
        guard canEdit, LibraryPages.categories.contains(page), library.pages[page].grid,
              (1...6).contains(count), library.pages[page].columns != count else { return }
        var draft = library
        draft.pages[page].resize(count)
        saveLibrary(draft)
    }

    func saveLibrary(_ draft: LibraryLayout) {
        guard let storage, !draft.visible.isEmpty else { return }
        storage.saveLibrary(draft, replacing: library)
        library = draft
    }

    @Published public private(set) var discover = DiscoverLayout()
    func saveDiscover(_ draft: DiscoverLayout) {
        guard let storage, !draft.visible.isEmpty else { return }
        storage.saveDiscover(draft, replacing: discover)
        discover = draft
    }

    @Published public private(set) var displays = [String: ShelfDisplay]()
    @Published public private(set) var importDismissed = false
    public func dismissImport() {
        guard let storage else { return }
        storage.defaults.set(true, forKey: storage.key + ".dismissedImport")
        importDismissed = true
    }

    public func invalidateHistory() {
        checkedAt = nil
        yearOffer = nil
    }

    @Published public private(set) var dismissedYear = 0
    @Published public private(set) var yearOffer: YearSummary?
    private var checkedAt: TimeInterval?
    private var calendarKey = ""

    public func checkYear(_ session: DroppedNeedle.LibrarySession) async throws {
        guard let owner = storageKey else { return }
        let zone = TimeZone.current.identifier
        let now = ProcessInfo.processInfo.systemUptime
        let date = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day], from: Date())
        guard let year = date.year, let month = date.month, let day = date.day,
              let target = homeTicketYear(year: year, month: month, day: day), target > dismissedYear else {
            yearOffer = nil
            checkedAt = nil
            return
        }
        let calendar = zone + String(target)
        if calendarKey == calendar, let checkedAt, now - checkedAt < 900 { return }
        yearOffer = nil
        let latest = try await session.listeningYears(zone: zone)?.first(where: { $0.year == target && $0.available })
        try Task.checkCancellation()
        guard owner == storageKey else { return }
        yearOffer = latest
        checkedAt = now
        calendarKey = calendar
    }

    public func dismissYear(_ year: Int) {
        guard let owner = storageKey, year == 0 || (year > dismissedYear && year <= 9999) else { return }
        checkedAt = nil
        dismissedYear = year
        UserDefaults.standard.set(year, forKey: owner + ".dismissedYear")
    }

    public func saveYear(_ session: DroppedNeedle.LibrarySession, review: ListeningYear) async throws -> Pin {
        guard let owner = storageKey else { throw DNError.denied }
        let year = String(review.summary.year)
        let key = owner + ".yearDraft." + year
        let prefs = UserDefaults.standard
        let draft = prefs.string(forKey: key) ?? "Your Year " + year + " [OH-" + String(UUID().uuidString.lowercased().prefix(13)) + "]"
        prefs.set(draft, forKey: key)
        let result = try await session.saveYear(review, draft: draft)
        prefs.removeObject(forKey: key)
        return result
    }

    public func forgetSession(_ session: DroppedNeedle.LibrarySession) {
        UserDefaults.standard.removeObject(forKey: "profile." + session.offlineScope)
    }

    // A cached profile can become reachable without rebuilding the player.
    // prepareBoards rechecks newProfile after its await to protect listener edits.
    package func resumeBoards(_ session: DroppedNeedle.LibrarySession) async throws {
        guard var store = storage, store.newProfile, !session.policy.deferHistory else { return }
        try await store.prepareBoards(session)
        try Task.checkCancellation()
        guard storageKey == store.key, store.initialBoards != nil else { return }
        layout = store.recover()
        discover = store.discover()
    }

    public func connect(_ session: DroppedNeedle.LibrarySession, rememberedPhone: Bool = false) async throws -> ListenerProfile? {
        guard storage == nil else { return nil }
        let lookup = rememberedPhone ? "profile." + session.offlineScope : nil
        var scope: Data?
        let profile = try await resolveProfile(fetch: {
            let owner = try await session.homeScope()
            scope = owner
            let digest = SHA256.hash(data: owner).map { String(format: "%02x", $0) }.joined()
            return "pins.v1." + digest
        }, cached: { lookup.flatMap { UserDefaults.standard.string(forKey: $0) } })
        try Task.checkCancellation()
        if profile.offline { session.policy.usingCachedProfile(true) }
        let key = profile.key
        var store = HomeStorage(defaults: .standard, key: key)
        if !profile.offline { try await store.prepareBoards(session) }
        try Task.checkCancellation()
        if let lookup { UserDefaults.standard.set(key, forKey: lookup) }
        layout = store.recover()
        searches = store.searches
        displays = store.displays()
        discover = store.discover()
        library = store.library()
        let saved = try? store.filters()
        filters = saved ?? []
        filtersAvailable = saved != nil
        if let data = UserDefaults.standard.data(forKey: key + ".art") {
            gallery = (try? JSONDecoder().decode(CollectionGallery.self, from: data)) ?? CollectionGallery()
        }
        importDismissed = store.defaults.bool(forKey: key + ".dismissedImport")
        let hidden = UserDefaults.standard.integer(forKey: key + ".dismissedYear")
        dismissedYear = (1...9999).contains(hidden) ? hidden : 0
        storage = store
        playbackScope = rememberedPhone && !profile.offline ? scope : nil
        return profile
    }

    #if os(iOS)
    // Keep the old WebView out of the profile and playback startup path. Use
    // the latest saved layout if the listener pinned something during the read.
    public func recoverPlaylistPins(_ session: DroppedNeedle.LibrarySession) async {
        guard let scope = playbackScope, let key = storageKey, !session.offlineOnly,
              storage?.needsPlaylistRecovery == true else { return }
        do {
            let raw = try await EarlierPhoneStorage.playlistPins(scope)
            try Task.checkCancellation()
            guard !session.offlineOnly, scope == playbackScope, var current = storage,
                  key == current.key, current.needsPlaylistRecovery else { return }
            try current.recoverPlaylistPins(raw)
            let recovered = current.recover()
            if recovered != layout {
                storage = current
                layout = recovered
            }
        } catch {
            // Leave the receipt unset when the reader fails or the view goes away.
        }
    }
    #endif

    @Published public private(set) var gallery = CollectionGallery()

    public func refreshPlaylistTitles(_ picks: [Pick], requested: HomeLayout) {
        guard canPin else { return }
        update { $0.refreshPlaylistTitles(picks, requested: requested) }
    }

    public func refreshDailyMixes(_ picks: [Pick], opened: Pin? = nil) {
        update { $0.refreshDailyMixes(picks, opened: opened) }
    }

    public func rememberArt(_ picks: [Pick], detail: Pin? = nil, songs: [Track] = [], mix: DailyMix? = nil) {
        guard let storage else { return }
        var next = gallery
        next.remember(picks, detail: detail, songs: songs, mix: mix, pinned: Set(layout.pins.map(\.id)))
        guard next != gallery else { return }
        gallery = next
        if let data = try? JSONEncoder().encode(next) {
            UserDefaults.standard.set(data, forKey: storage.key + ".art")
        }
    }

    private func update(_ change: (inout HomeLayout) -> Void) {
        guard let storage else { return }
        var next = layout
        change(&next)
        guard next != layout else { return }
        do {
            try storage.save(next, replacing: layout)
            layout = next
        } catch { self.storage = nil }
    }

    public func reconcilePlaylist(_ pin: Pin, deleted: Bool) {
        update { $0.reconcilePlaylist(pin, deleted: deleted) }
    }
    public func rememberBatch(_ pin: Pin, songs: [Track]) { update { $0.rememberBatch(pin, songs: songs) } }
    public func rememberMix(_ mix: LibraryMix, songs: [Track]) { update { $0.rememberMix(mix, songs: songs) } }
    public func saveSmart(_ list: DeviceList) { update { $0.saveSmart(list) } }
    public func removeSmart(_ list: DeviceList) { update { $0.removeSmart(list) } }
    public func saveMix(_ mix: LibraryMix) { update { $0.saveMix(mix) } }
    public func removeMix(_ mix: LibraryMix) { update { $0.removeMix(mix) } }
    public func toggle(_ pin: Pin) { update { $0.toggle(pin) } }
    func saveDraft(_ draft: HomeLayout, styles: [String: ShelfDisplay], restoreYear: Bool) throws {
        guard let storage else { throw DNError.invalidResponse }
        try storage.save(draft, replacing: layout)
        storage.saveDisplays(styles, replacing: displays)
        layout = draft
        displays = styles
        if restoreYear { dismissYear(0) }
    }
}

public struct PinButton: View {
    @ObservedObject private var model: HomeModel
    private let pin: Pin
    private let suffix: String
    private let beforeToggle: () -> Void

    public init(_ pin: Pin, model: HomeModel, suffix: String = "", beforeToggle: @escaping () -> Void = {}) {
        self.beforeToggle = beforeToggle
        self.pin = pin
        self.model = model
        self.suffix = suffix
    }

    public var body: some View {
        if model.canPin {
            Button((model.layout.contains(pin) ? "Unpin" : "Pin") + suffix) {
                beforeToggle()
                model.toggle(pin)
            }
                .font(.caption)
        }
    }
}
#endif
