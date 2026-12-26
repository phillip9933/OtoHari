import Foundation

public enum ArtistWidget: String, CaseIterable, Codable, Identifiable, Sendable {
    case inLibrary
    case trackSpotlight
    case fullDiscography
    case bio
    case topSongs
    case favorites
    case rated
    case similarArtists

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .inLibrary: return "In your library"
        case .trackSpotlight: return "Track spotlight"
        case .fullDiscography: return "Full discography"
        case .bio: return "Artist bio"
        case .topSongs: return "Top Songs"
        case .favorites: return "My favorites"
        case .rated: return "My rated"
        case .similarArtists: return "Similar artists"
        }
    }

    public var subtitle: String {
        switch self {
        case .inLibrary: return "Horizontal album strip and library-only filter"
        case .trackSpotlight: return "Swipeable Top Songs, My Favorites, and My Rated"
        case .fullDiscography: return "Complete discography with request actions"
        case .bio: return "Biography and genre tags"
        case .topSongs: return "Standalone list ranked by ListenBrainz when available"
        case .favorites: return "Standalone list of favorite tracks"
        case .rated: return "Standalone list of rated tracks"
        case .similarArtists: return "Related artists in your library"
        }
    }
}

/// Device-only modular section layout for the artist page.
public struct ArtistPageLayout: Equatable, Codable, Sendable {
    public static let storageKey = "interface.artist.layout"
    public static let defaultWidgets: [ArtistWidget] = [
        .inLibrary,
        .trackSpotlight,
        .fullDiscography,
        .bio,
        .similarArtists
    ]

    public var widgets: [ArtistWidget]
    public var hidden: Set<ArtistWidget>

    public init(widgets: [ArtistWidget] = Self.defaultWidgets, hidden: Set<ArtistWidget> = []) {
        self.widgets = Self.deduplicated(widgets)
        self.hidden = hidden
    }

    public var visibleWidgets: [ArtistWidget] {
        widgets.filter { !hidden.contains($0) }
    }

    public var allOrderedWidgets: [ArtistWidget] {
        widgets + ArtistWidget.allCases.filter { !widgets.contains($0) }
    }

    public func isVisible(_ widget: ArtistWidget) -> Bool {
        widgets.contains(widget) && !hidden.contains(widget)
    }

    public mutating func setVisible(_ widget: ArtistWidget, _ visible: Bool) {
        if visible {
            hidden.remove(widget)
            if !widgets.contains(widget) {
                widgets.append(widget)
            }
        } else {
            hidden.insert(widget)
        }
    }

    public mutating func toggleVisibility(_ widget: ArtistWidget) {
        setVisible(widget, !isVisible(widget))
    }

    public mutating func move(_ widget: ArtistWidget, by delta: Int) {
        guard delta != 0, let index = widgets.firstIndex(of: widget) else { return }
        let target = index + delta
        guard widgets.indices.contains(target) else { return }
        let item = widgets.remove(at: index)
        widgets.insert(item, at: target)
    }

    public mutating func move(fromOffsets source: IndexSet, toOffset destination: Int) {
        var updated = widgets
        let moving = source.sorted().compactMap { updated.indices.contains($0) ? updated[$0] : nil }
        for index in source.sorted(by: >) where updated.indices.contains(index) {
            updated.remove(at: index)
        }
        let adjustedDestination = destination - source.filter { $0 < destination }.count
        let clamped = max(0, min(adjustedDestination, updated.count))
        updated.insert(contentsOf: moving, at: clamped)
        widgets = Self.deduplicated(updated)
    }

    public mutating func reset() {
        self = ArtistPageLayout()
    }

    private enum CodingKeys: String, CodingKey {
        case widgets
        case hidden
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let rawWidgets = try container.decodeIfPresent([String].self, forKey: .widgets)
        let rawHidden = try container.decodeIfPresent([String].self, forKey: .hidden)

        let decodedWidgets: [ArtistWidget]
        if let rawWidgets {
            let known = Self.deduplicated(rawWidgets.compactMap(ArtistWidget.init(rawValue:)))
            decodedWidgets = (!rawWidgets.isEmpty && known.isEmpty) ? Self.defaultWidgets : known
        } else {
            decodedWidgets = Self.defaultWidgets
        }

        let decodedHidden = Set((rawHidden ?? []).compactMap(ArtistWidget.init(rawValue:)))
        self.widgets = decodedWidgets
        self.hidden = decodedHidden
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(widgets.map(\.rawValue), forKey: .widgets)
        try container.encode(hidden.map(\.rawValue).sorted(), forKey: .hidden)
    }

    public func encode() throws -> Data {
        try JSONEncoder().encode(self)
    }

    public init(saved: Data?) {
        self = Self.decode(from: saved)
    }

    public static func decode(from data: Data?) -> ArtistPageLayout {
        guard let data, !data.isEmpty,
              let decoded = try? JSONDecoder().decode(ArtistPageLayout.self, from: data) else {
            return ArtistPageLayout()
        }
        return decoded
    }

    public static func load(from defaults: UserDefaults = .standard, key: String = storageKey) -> ArtistPageLayout {
        if let data = defaults.data(forKey: key) {
            return decode(from: data)
        }
        if let string = defaults.string(forKey: key), let data = string.data(using: .utf8) {
            return decode(from: data)
        }
        return ArtistPageLayout()
    }

    public func save(to defaults: UserDefaults = .standard, key: String = Self.storageKey) {
        guard let data = try? encode() else { return }
        defaults.set(data, forKey: key)
    }

    public static func reset(in defaults: UserDefaults = .standard, key: String = storageKey) {
        ArtistPageLayout().save(to: defaults, key: key)
    }

    private static func deduplicated(_ list: [ArtistWidget]) -> [ArtistWidget] {
        var seen = Set<ArtistWidget>()
        return list.filter { seen.insert($0).inserted }
    }
}
