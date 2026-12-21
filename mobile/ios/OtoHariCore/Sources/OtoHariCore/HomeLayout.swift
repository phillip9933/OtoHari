import Foundation

/// One device's Home for one DN profile. Navigation and input belong to the host.
public struct HomeLayout: Equatable, Sendable {
    public private(set) var pins: [Pin]
    public private(set) var recent: Bool

    public private(set) var smart: [DeviceList]
    public private(set) var mixes: [LibraryMix]
    public private(set) var shelves: [HomeShelf]

    public private(set) var titles: [HomeShelf: String]
    public func title(_ shelf: HomeShelf) -> String { titles[shelf] ?? shelf.title }
    public func title(_ shelf: HomeShelf, _ language: AppLanguage) -> String { titles[shelf] ?? shelf.label(language) }

    public static func cleanTitle(_ value: String?) -> String? {
        guard let value else { return nil }
        var result = ""
        for scalar in value.trimmingCharacters(in: .whitespacesAndNewlines).unicodeScalars {
            if result.utf16.count + scalar.utf16.count > 64 { break }
            if CharacterSet.controlCharacters.contains(scalar) && scalar.value <= 159 { return nil }
            result.unicodeScalars.append(scalar)
        }
        result = result.trimmingCharacters(in: .whitespacesAndNewlines)
        return result.isEmpty ? nil : result
    }

    public mutating func rename(_ shelf: HomeShelf, _ value: String) {
        titles[shelf] = Self.cleanTitle(value)
    }

    public init(pins: [Pin] = [], recent: Bool = true, shelves: [HomeShelf] = [], mixes: [LibraryMix] = [], smart: [DeviceList] = [],
                titles: [HomeShelf: String] = [:]) {
        self.titles = titles.compactMapValues { Self.cleanTitle($0) }
        self.smart = smart
        self.mixes = mixes
        var seen = Set<String>()
        self.pins = pins.filter { (!$0.catalogOnly || $0.catalogTile != nil) && seen.insert($0.id).inserted }
        self.recent = recent
        var ids = Set<HomeShelf>()
        self.shelves = shelves.filter { ids.insert($0).inserted }
    }

    public func contains(_ pin: Pin) -> Bool { pins.contains { $0.id == pin.id } }

    // Play a finite batch only for stations and Mix Builder recipes. Keep Daily
    // Mix on its own detail route and snapshot the saved seeds before awaiting DN.
    public func playbackPlan(_ pin: Pin) -> PinnedPlan? {
        guard let saved = pins.first(where: { $0.id == pin.id }) else { return nil }
        switch saved.kind {
        case .radio: return PinnedPlan(pin: saved, mix: nil)
        case .customMix:
            let matches = mixes.filter { $0.pin.id == saved.id }
            guard matches.count == 1 else { return nil }
            return PinnedPlan(pin: saved, mix: matches[0])
        default: return nil
        }
    }

    public struct PinnedPlan: Equatable, Sendable {
        public let pin: Pin
        public let mix: LibraryMix?
        public func load(_ session: DroppedNeedle.LibrarySession) async throws -> [Track] {
            if let mix { return try await session.buildMix(mix) }
            if pin.kind == .radio { return try await session.openRadio(pin, excludeTrackIDs: pin.lastBatch ?? []) }
            return try await session.open(pin).items
        }
    }

    public mutating func reconcilePlaylist(_ pin: Pin, deleted: Bool) {
        guard pin.kind == .playlist || pin.kind == .smart, let index = pins.firstIndex(where: { $0.id == pin.id }) else { return }
        if deleted { pins.remove(at: index) } else { pins[index] = pin }
    }

    // Only update names of pins that still match the snapshot taken before the request.
    public mutating func refreshPlaylistTitles(_ picks: [Pick], requested: HomeLayout) {
        guard !picks.isEmpty, pins.contains(where: { $0.kind == .playlist || $0.kind == .smart }) else { return }
        let previous = Dictionary(grouping: requested.pins, by: \.id)
        let summaries = Dictionary(grouping: picks.filter { $0.pin.kind == .playlist || $0.pin.kind == .smart }, by: \.pin.id)
        for index in pins.indices {
            let pin = pins[index]
            guard let rows = summaries[pin.id], rows.count == 1, previous[pin.id] == [pin] else { continue }
            let title = rows[0].pin.title
            guard !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  !title.unicodeScalars.contains(where: { $0.value <= 159 && CharacterSet.controlCharacters.contains($0) }) else { continue }
            pins[index].title = title
        }
    }

    /// DN reuses a slot on a new day. Never remove a pin just because a slot is absent.
    public mutating func refreshDailyMixes(_ picks: [Pick], opened: Pin? = nil) {
        guard pins.contains(where: { $0.kind == .mix }) else { return }
        var current = [String: Pin]()
        for item in picks where item.pin.kind == .mix { current[item.pin.id] = item.pin }
        if let opened, opened.kind == .mix { current[opened.id] = opened }
        for index in pins.indices {
            guard var updated = current[pins[index].id] else { continue }
            // A reused slot must never label yesterday's batch as a different mix.
            if updated.title == pins[index].title { updated.lastBatch = pins[index].lastBatch }
            pins[index] = updated
        }
    }

    /// Use the current listener's pins even when a navigation entry still holds an older batch.
    public func savedBatch(_ pin: Pin, downloads: DownloadIndex? = nil) -> [String] {
        // Kept playlists have their own ordered snapshot. A pin is only a shortcut.
        if pin.kind == .playlist || pin.kind == .smart {
            guard let downloads, let key = DownloadCollection(pin)?.id,
                  downloads.policy.sources.contains(where: { $0.id == key }) else { return [] }
            return (downloads.members[key] ?? []).filter { !downloads.excluded.contains($0) }
        }
        guard pin.kind == .mix || pin.kind == .radio,
              let match = pins.first(where: { $0.id == pin.id && (pin.kind != .mix || $0.title == pin.title) })
        else { return [] }
        return Array((match.lastBatch ?? []).prefix(100))
    }

    public mutating func rememberBatch(_ pin: Pin, songs: [Track]) {
        guard pin.kind == .mix || pin.kind == .radio, !songs.isEmpty,
              let index = pins.firstIndex(where: { $0.id == pin.id && (pin.kind != .mix || $0.title == pin.title) })
        else { return }
        pins[index] = pins[index].remembering(songs)
    }

    public mutating func toggle(_ pin: Pin) {
        guard !pin.catalogOnly || pin.catalogTile != nil else { return }
        if contains(pin) { pins.removeAll { $0.id == pin.id } }
        else { pins.append(pin) }
    }

    public mutating func move(_ pin: Pin, by step: Int) {
        guard let from = pins.firstIndex(where: { $0.id == pin.id }) else { return }
        let (to, overflow) = from.addingReportingOverflow(step)
        guard !overflow, pins.indices.contains(to), from != to else { return }
        let value = pins.remove(at: from)
        pins.insert(value, at: to)
    }

    public mutating func toggle(_ shelf: HomeShelf) {
        if let index = shelves.firstIndex(of: shelf) { shelves.remove(at: index) }
        else { shelves.append(shelf) }
    }

    public mutating func move(_ shelf: HomeShelf, by step: Int) {
        guard let from = shelves.firstIndex(of: shelf) else { return }
        let (to, overflow) = from.addingReportingOverflow(step)
        guard !overflow, shelves.indices.contains(to), from != to else { return }
        let value = shelves.remove(at: from)
        shelves.insert(value, at: to)
    }

    public mutating func rememberMix(_ mix: LibraryMix, songs: [Track]) {
        guard !songs.isEmpty, let index = mixes.firstIndex(where: {
            $0.id == mix.id && $0.mode == mix.mode && $0.seeds == mix.seeds
        }) else { return }
        var seen = Set<String>()
        mixes[index].lastPlan = Array(songs.map { $0.id }.filter { seen.insert($0).inserted }.prefix(25))
    }

    public mutating func saveSmart(_ list: DeviceList) {
        guard list.valid else { return }
        if let index = smart.firstIndex(where: { $0.id == list.id }) { smart[index] = list }
        else { smart.append(list) }
        if let index = pins.firstIndex(where: { $0.id == list.pin.id }) { pins[index] = list.pin }
    }

    public mutating func removeSmart(_ list: DeviceList) {
        guard smart.contains(list) else { return }
        smart.removeAll { $0.id == list.id }
        pins.removeAll { $0.id == list.pin.id }
    }

    public mutating func saveMix(_ definition: LibraryMix) {
        var mix = definition
        mix.lastPlan = mixes.first { $0.id == mix.id && $0.mode == mix.mode && $0.seeds == mix.seeds }?.lastPlan
        guard mix.valid else { return }
        if let index = mixes.firstIndex(where: { $0.id == mix.id }) { mixes[index] = mix }
        else { mixes.append(mix) }
        if let index = pins.firstIndex(where: { $0.id == mix.pin.id }) { pins[index] = mix.pin }
    }

    public mutating func removeMix(_ mix: LibraryMix) {
        guard mixes.contains(mix) else { return }
        mixes.removeAll { $0.id == mix.id }
        pins.removeAll { $0.id == mix.pin.id }
    }

    public mutating func toggleRecent() { recent.toggle() }
}

public extension Pin {
    var directTrack: Track? { kind == .track ? track : nil }
}
