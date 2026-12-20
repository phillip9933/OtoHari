import Foundation

public enum CarTab: String, CaseIterable, Codable, Hashable, Sendable {
    case library
    case playlists
    case favorites
    case downloads
    case pinned
    case queue
    case recent
    case discover

    public var title: String {
        switch self {
        case .library: return "Library"
        case .playlists: return "Playlists"
        case .favorites: return "Favorites"
        case .downloads: return "Downloads"
        case .pinned: return "Pinned"
        case .queue: return "Play Queue"
        case .recent: return "Recently played"
        case .discover: return "Discover"
        }
    }

    public var systemImage: String {
        switch self {
        case .library: return "music.note.house"
        case .playlists: return "music.note.list"
        case .favorites: return "heart"
        case .downloads: return "arrow.down.circle"
        case .pinned: return "pin"
        case .queue: return "list.bullet"
        case .recent: return "clock"
        case .discover: return "sparkles"
        }
    }

    public var prefersGrid: Bool {
        self == .playlists || self == .pinned || self == .discover
    }
}

public enum CarAction: String, CaseIterable, Codable, Hashable, Sendable {
    case favorite
    case shuffle
    case repeatMode = "repeat"
    case trackRadio = "radio"
    case speed

    public var title: String {
        switch self {
        case .favorite: return "Favorite"
        case .shuffle: return "Shuffle"
        case .repeatMode: return "Repeat"
        case .trackRadio: return "Track radio"
        case .speed: return "Playback speed"
        }
    }
}

/// Per-listener customization for CarPlay browse tabs and Now Playing controls.
public struct CarLayout: Equatable, Codable, Sendable {
    public static let maxTabs = 4
    public static let maxActions = 4
    public static let defaultTabs: [CarTab] = [.library, .playlists, .favorites, .downloads]
    public static let defaultActions: [CarAction] = [.favorite, .shuffle, .repeatMode, .trackRadio]

    public var tabs: [CarTab]
    public var gridBrowse: Bool
    public var showArtwork: Bool
    public var offlineOnly: Bool
    public var actions: [CarAction]

    public init(
        tabs: [CarTab] = Self.defaultTabs,
        gridBrowse: Bool = true,
        showArtwork: Bool = true,
        offlineOnly: Bool = false,
        actions: [CarAction] = Self.defaultActions
    ) {
        self.tabs = Self.sanitizeTabs(tabs)
        self.gridBrowse = gridBrowse
        self.showArtwork = showArtwork
        self.offlineOnly = offlineOnly
        self.actions = Self.sanitizeActions(actions)
    }

    public var normalizedTabs: [CarTab] { Self.sanitizeTabs(tabs) }
    public var normalizedActions: [CarAction] { Self.sanitizeActions(actions) }

    public func effectiveTabs(limit: Int, downloads: Bool, sessionOffline: Bool = false) -> [CarTab] {
        let cap = limit > 0 ? limit : Self.maxTabs
        if sessionOffline || offlineOnly {
            var offlineTabs: [CarTab] = []
            if downloads { offlineTabs.append(.downloads) }
            if normalizedTabs.contains(.queue) { offlineTabs.append(.queue) }
            return Array(offlineTabs.prefix(cap))
        }
        let filtered = normalizedTabs.filter { downloads || $0 != .downloads }
        let result = filtered.isEmpty ? [CarTab.library] : filtered
        return Array(result.prefix(cap))
    }

    public mutating func toggleTab(_ tab: CarTab) {
        var current = normalizedTabs
        if let index = current.firstIndex(of: tab) {
            guard current.count > 1 else { return }
            current.remove(at: index)
        } else {
            guard current.count < Self.maxTabs else { return }
            current.append(tab)
        }
        tabs = current
    }

    public mutating func moveTab(_ tab: CarTab, by delta: Int) {
        var current = normalizedTabs
        guard let index = current.firstIndex(of: tab) else { return }
        let target = index + delta
        guard current.indices.contains(target) else { return }
        let item = current.remove(at: index)
        current.insert(item, at: target)
        tabs = current
    }

    public mutating func toggleAction(_ action: CarAction) {
        var current = normalizedActions
        if let index = current.firstIndex(of: action) {
            current.remove(at: index)
        } else {
            guard current.count < Self.maxActions else { return }
            current.append(action)
        }
        actions = current
    }

    public mutating func moveAction(_ action: CarAction, by delta: Int) {
        var current = normalizedActions
        guard let index = current.firstIndex(of: action) else { return }
        let target = index + delta
        guard current.indices.contains(target) else { return }
        let item = current.remove(at: index)
        current.insert(item, at: target)
        actions = current
    }

    public func encode() throws -> Data { try JSONEncoder().encode(self) }

    public init(saved: Data?) {
        self = saved.flatMap { try? JSONDecoder().decode(Self.self, from: $0) } ?? Self()
    }

    public init(from decoder: Decoder) throws {
        let row = try decoder.container(keyedBy: CodingKeys.self)
        let rawTabs = (try? row.decode([String].self, forKey: .tabs))?.compactMap(CarTab.init(rawValue:)) ?? Self.defaultTabs
        let rawActions = (try? row.decode([String].self, forKey: .actions))?.compactMap(CarAction.init(rawValue:)) ?? Self.defaultActions
        tabs = Self.sanitizeTabs(rawTabs)
        gridBrowse = (try? row.decode(Bool.self, forKey: .gridBrowse)) ?? true
        showArtwork = (try? row.decode(Bool.self, forKey: .showArtwork)) ?? true
        offlineOnly = (try? row.decode(Bool.self, forKey: .offlineOnly)) ?? false
        actions = Self.sanitizeActions(rawActions)
    }

    private static func sanitizeTabs(_ raw: [CarTab]) -> [CarTab] {
        var seen = Set<CarTab>()
        var unique: [CarTab] = []
        for tab in raw where seen.insert(tab).inserted {
            unique.append(tab)
            if unique.count == maxTabs { break }
        }
        return unique.isEmpty ? defaultTabs : unique
    }

    private static func sanitizeActions(_ raw: [CarAction]) -> [CarAction] {
        var seen = Set<CarAction>()
        var unique: [CarAction] = []
        for action in raw where seen.insert(action).inserted {
            unique.append(action)
            if unique.count == maxActions { break }
        }
        return unique
    }
}
