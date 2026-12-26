/// Resolve using the available window in points, including in split view.
public enum LayoutTarget: String, CaseIterable, Sendable, Identifiable {
    public var id: String { rawValue }
    case phonePortrait = "phone-portrait", phoneLandscape = "phone-landscape"
    case tabletPortrait = "tablet-portrait", tabletLandscape = "tablet-landscape"
    case tv

    public var title: String {
        switch self {
        case .phonePortrait: return "Phone portrait"
        case .phoneLandscape: return "Phone landscape"
        case .tabletPortrait: return "Tablet portrait"
        case .tabletLandscape: return "Tablet landscape"
        case .tv: return "TV"
        }
    }

    public var wide: Bool { self != .phonePortrait && self != .tabletPortrait }
    public var ratio: Double {
        switch self {
        case .tabletPortrait: return 0.75
        case .tabletLandscape: return 4.0 / 3
        default: return wide ? 1.78 : 0.58
        }
    }

    public var suffix: String {
        switch self {
        case .phonePortrait: return ".player"
        case .phoneLandscape: return ".player-wide"
        default: return ".player-" + rawValue
        }
    }

    public var fallback: LayoutTarget? {
        switch self {
        case .tabletPortrait: return .phonePortrait
        case .tabletLandscape, .tv: return .phoneLandscape
        default: return nil
        }
    }

    public func source(in grids: [LayoutTarget: PlayerGrid]) -> LayoutTarget? {
        if grids[self] != nil { return self }
        guard let fallback, grids[fallback] != nil else { return nil }
        return fallback
    }

    public func resolve(_ grids: [LayoutTarget: PlayerGrid]) -> PlayerGrid? {
        source(in: grids).flatMap { grids[$0] }
    }

    private static let portraitStarter = PlayerGrid.starter(wide: false)
    private static let wideStarter = PlayerGrid.starter(wide: true)

    /// Custom and inherited layouts already own their playback bar.
    public func playerGrid(_ grids: [LayoutTarget: PlayerGrid], bar: TimelineOptions) -> PlayerGrid {
        if let grid = resolve(grids) { return grid }
        let grid = wide ? Self.wideStarter : Self.portraitStarter
        guard var tile = grid.item(.timeline), tile.timeline != bar else { return grid }
        tile.timeline = bar
        return grid.placing(tile) ?? grid
    }

    public static func automatic(width: Double, height: Double, television: Bool) -> LayoutTarget {
        if television { return .tv }
        if min(width, height) >= 600 { return width > height ? .tabletLandscape : .tabletPortrait }
        return width > height ? .phoneLandscape : .phonePortrait
    }
}
