import Foundation
import OtoHariCore

/// Preserve existing app-local keys, including the inverted visibility preference.
struct HomeStorage {
    let defaults: UserDefaults
    let key: String

    var searches: RecentSearches {
        RecentSearches(defaults.data(forKey: key + ".searches.v1"))
    }

    func saveSearches(_ searches: RecentSearches) {
        let name = key + ".searches.v1"
        if searches.rows.isEmpty { defaults.removeObject(forKey: name) }
        else if let data = searches.encoded { defaults.set(data, forKey: name) }
    }

    var initialBoards: BoardDefaults? { BoardDefaults(encoded: defaults.string(forKey: key + ".boardDefaults")) }

    var newProfile: Bool {
        let names = ["boardDefaults", "shelves", "hideRecent", "filters", "mixes", "smart", "discover.order", "library.order"]
        return defaults.object(forKey: key) == nil &&
            names.allSatisfy { defaults.object(forKey: key + "." + $0) == nil } &&
            ShelfDisplay.keys.allSatisfy { defaults.object(forKey: key + ".display." + $0) == nil && defaults.object(forKey: key + ".title." + $0) == nil }
    }

    @MainActor func prepareBoards(_ session: DroppedNeedle.LibrarySession) async throws {
        guard newProfile, let seed = try await session.boardDefaults() else { return }
        try Task.checkCancellation()
        guard newProfile else { return }
        defaults.set(seed.encoded, forKey: key + ".boardDefaults")
    }

    func filters() throws -> [FilteredSection] {
        guard let value = defaults.object(forKey: key + ".filters") else { return [] }
        guard let data = value as? Data else { throw DNError.invalidResponse }
        return try FilteredSection.decode(data)
    }

    func saveFilters(_ list: [FilteredSection], preserving layout: LibraryLayout? = nil) throws {
        let encoded = try FilteredSection.encode(list)
        // A legacy layout can depend on whether any filter is in Library.
        // Keep the same rows after saving the first or removing the last one.
        if let layout, defaults.object(forKey: key + ".library.links") == nil,
           layout.linksByDefault || layout.usesDefaultSections {
            defaults.set(layout.order, forKey: key + ".library.order")
            defaults.set(layout.linksByDefault, forKey: key + ".library.links")
        }
        defaults.set(encoded, forKey: key + ".filters")
    }

    func library(phone: Bool = false, hasFilters: Bool = false) -> LibraryLayout {
        var layout = LibraryLayout(order: defaults.string(forKey: key + ".library.order")) {
            defaults.string(forKey: key + ".display." + $0.displayKey)
        }
        for block in LibraryBlock.allCases {
            layout.rename(block, defaults.string(forKey: key + ".title." + block.displayKey))
        }
        for page in LibraryPages.categories {
            if let value = defaults.string(forKey: key + ".library.page." + page.rawValue), let display = ShelfDisplay(value) {
                layout.pages[page] = display
            }
        }
        if phone {
            layout.resolvePhone(savedLinks: defaults.object(forKey: key + ".library.links") as? Bool, hasFilters: hasFilters)
        }
        return layout
    }

    func saveLibrary(_ draft: LibraryLayout, replacing old: LibraryLayout) {
        guard !draft.visible.isEmpty else { return }
        defaults.set(draft.order, forKey: key + ".library.order")
        defaults.set(draft.linksByDefault, forKey: key + ".library.links")
        for page in LibraryPages.categories where draft.pages[page] != old.pages[page] {
            defaults.set(draft.pages[page].encoded, forKey: key + ".library.page." + page.rawValue)
        }
        for block in LibraryBlock.allCases where draft.titles[block] != old.titles[block] {
            defaults.set(draft.titles[block], forKey: key + ".title." + block.displayKey)
        }
        for block in LibraryBlock.allCases where draft.displays[block] != old.displays[block] {
            defaults.set(draft.displays[block]?.encoded, forKey: key + ".display." + block.displayKey)
        }
    }

    func discover() -> DiscoverLayout {
        var layout = DiscoverLayout(order: defaults.string(forKey: key + ".discover.order") ?? initialBoards?.discover.order) {
            defaults.string(forKey: key + ".display." + $0.displayKey)
        }
        for block in DiscoverBlock.allCases {
            layout.rename(block, defaults.string(forKey: key + ".title." + block.displayKey))
        }
        return layout
    }

    func saveDiscover(_ draft: DiscoverLayout, replacing old: DiscoverLayout) {
        guard !draft.visible.isEmpty else { return }
        defaults.set(draft.order, forKey: key + ".discover.order")
        for block in DiscoverBlock.allCases where draft.titles[block] != old.titles[block] {
            defaults.set(draft.titles[block], forKey: key + ".title." + block.displayKey)
        }
        for block in DiscoverBlock.allCases where draft.displays[block] != old.displays[block] {
            defaults.set(draft.displays[block]?.encoded, forKey: key + ".display." + block.displayKey)
        }
    }

    func displays() -> [String: ShelfDisplay] {
        var result = [String: ShelfDisplay]()
        for id in ShelfDisplay.keys {
            if let raw = defaults.string(forKey: key + ".display." + id) { result[id] = ShelfDisplay(raw) }
        }
        return result
    }

    func saveDisplays(_ next: [String: ShelfDisplay], replacing old: [String: ShelfDisplay]) {
        for id in ShelfDisplay.keys where next[id] != old[id] {
            defaults.set(next[id]?.encoded, forKey: key + ".display." + id)
        }
    }

    // A failed archive stays read-only while other collections and playback remain usable.
    private(set) var canPin = true
    private(set) var canSaveSmart = true
    private(set) var canSaveMixes = true

    private func records<T: Decodable>(_ type: T.Type, key: String) throws -> [T] {
        guard let value = defaults.object(forKey: key) else { return [] }
        guard let data = value as? Data else { throw DNError.invalidResponse }
        return try JSONDecoder().decode([T].self, from: data)
    }

    func load() throws -> HomeLayout {
        var reader = self
        let layout = reader.recover()
        guard reader.canPin, reader.canSaveSmart, reader.canSaveMixes else { throw DNError.invalidResponse }
        return layout
    }

    mutating func recover() -> HomeLayout {
        let pins = try? records(Pin.self, key: key)
        canPin = pins != nil
        let seed = initialBoards
        let shelves = defaults.stringArray(forKey: key + ".shelves")?.compactMap(HomeShelf.init(rawValue:)) ?? seed?.home ?? []
        let hidden = defaults.object(forKey: key + ".hideRecent") == nil ? seed != nil : defaults.bool(forKey: key + ".hideRecent")
        let smart = (try? records(DeviceList.self, key: key + ".smart")).flatMap { rows in
            rows.allSatisfy({ $0.valid }) && Set(rows.map { $0.id }).count == rows.count ? rows : nil
        }
        canSaveSmart = smart != nil
        let mixes = (try? records(LibraryMix.self, key: key + ".mixes")).flatMap { rows in
            rows.allSatisfy({ $0.valid }) && Set(rows.map { $0.id }).count == rows.count ? rows : nil
        }
        canSaveMixes = mixes != nil
        var titles = [HomeShelf: String]()
        for shelf in HomeShelf.allCases {
            titles[shelf] = defaults.string(forKey: key + ".title." + shelf.rawValue)
        }
        return HomeLayout(pins: pins ?? [], recent: !hidden, shelves: shelves, mixes: mixes ?? [], smart: smart ?? [], titles: titles)
    }

    // Independent of settings migration so earlier native previews receive the same one-time recovery.
    var needsPlaylistRecovery: Bool { defaults.object(forKey: key + ".playlistPins18") == nil }

    mutating func recoverPlaylistPins(_ raw: String?) throws {
        guard needsPlaylistRecovery else { return }
        if let raw {
            let current = recover()
            guard canPin else { return }
            let earlier = try EarlierPins(raw: raw, draft: current, allowSmart: canSaveSmart)
            try save(earlier.addingPlaylists(to: current), replacing: current)
        }
        defaults.set(true, forKey: key + ".playlistPins18")
    }

    func save(_ layout: HomeLayout, replacing old: HomeLayout) throws {
        guard canPin || layout.pins == old.pins, canSaveSmart || layout.smart == old.smart,
              canSaveMixes || layout.mixes == old.mixes else { throw DNError.invalidResponse }
        if layout.smart != old.smart { defaults.set(try JSONEncoder().encode(layout.smart), forKey: key + ".smart") }
        if layout.mixes != old.mixes { defaults.set(try JSONEncoder().encode(layout.mixes), forKey: key + ".mixes") }
        if layout.pins != old.pins { defaults.set(try JSONEncoder().encode(layout.pins), forKey: key) }
        for shelf in HomeShelf.allCases where layout.titles[shelf] != old.titles[shelf] {
            defaults.set(layout.titles[shelf], forKey: key + ".title." + shelf.rawValue)
        }
        if layout.shelves != old.shelves {
            let previous = defaults.stringArray(forKey: key + ".shelves") ?? []
            defaults.set(layout.shelves.preservingUnknown(previous), forKey: key + ".shelves")
        }
        if layout.recent != old.recent { defaults.set(!layout.recent, forKey: key + ".hideRecent") }
    }
}
