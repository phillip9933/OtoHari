import Foundation

public enum LcdPanel: String, Codable, CaseIterable, Sendable {
    case amber, green, cyan, silver
    public var title: String {
        switch self {
        case .amber: return "Amber"
        case .green: return "Matrix green"
        case .cyan: return "Ice cyan"
        case .silver: return "Silver"
        }
    }
    public var palette: Palette {
        let surface, ink: Int
        switch self {
        case .amber: (surface, ink) = (0x24170b, 0xffca70)
        case .green: (surface, ink) = (0x0c2215, 0xabe999)
        case .cyan: (surface, ink) = (0x0b2027, 0x9ce6ff)
        case .silver: (surface, ink) = (0xc9d4cb, 0x1b302e)
        }
        return Palette(surface, surface, ink, ink, ink)
    }
    public static let choices = ["None"] + allCases.map(\.title)
}

public extension PlayerField {
    var supportsLcd: Bool { metadata || progress || self == .quality }
}

public extension PlayerTile {
    var lcd: LcdPanel? { rotary == true ? nil : appearance.lcdPanel }
    // Derive the face for rendering only. Keep custom colors, borders and
    // the original playback bar available when the listener removes the LCD.
    var lcdFace: Self {
        guard lcd != nil else { return self }
        var copy = self
        if field.metadata { copy.infoStyle = .display }
        if field.progress { copy.timeline.seekStyle = .lcd }
        copy.appearance.controlColorMode = nil
        copy.appearance.controlFaceColor = nil
        copy.appearance.controlIndicatorColor = nil
        copy.backgroundTint = nil
        copy.backgroundOpacity = nil
        copy.cornerRadius = nil
        copy.borderWidth = nil
        return copy
    }
}

public struct TrackCardBounds: Sendable, Equatable {
    public let x, y, right, bottom: Int

    public init?(_ tiles: [PlayerTile]) {
        let fields = tiles.filter { $0.rim == nil && $0.field.skinLayer == .card }
        guard let x = fields.map(\.x).min(), let y = fields.map(\.y).min(),
              let right = fields.map({ $0.x + $0.w }).max(),
              let bottom = fields.map({ $0.y + $0.h }).max() else { return nil }
        self.x = x
        self.y = y
        self.right = right
        self.bottom = bottom
    }

    public func contains(_ tile: PlayerTile) -> Bool {
        tile.rim == nil && !tile.backdrop && tile.x >= x && tile.y >= y &&
            tile.x + tile.w <= right && tile.y + tile.h <= bottom
    }

    fileprivate func intersects(_ tile: PlayerTile) -> Bool {
        tile.rim == nil && !tile.backdrop && tile.x < right && tile.x + tile.w > x &&
            tile.y < bottom && tile.y + tile.h > y
    }
}

public extension PlayerGrid {
    /// Never recolor a locked or unselected item caught inside the bounding box.
    func selectedCard(_ ids: Set<String>) -> TrackCardBounds? {
        guard let playerSkin, playerSkin.card != .none, let bounds = TrackCardBounds(tiles) else { return nil }
        let inside = tiles.filter(bounds.intersects)
        guard !inside.isEmpty, inside.allSatisfy({ bounds.contains($0) && ids.contains($0.id) && !locked($0.field) })
        else { return nil }
        return bounds
    }

    func styleDisplay(ids: Set<String>, tint: LcdPanel?) -> Self {
        guard let card = selectedCard(ids), var style = playerSkin else { return withLcd(tint, ids: ids) }
        if let tint, let finish = PlayerSkin.Card(rawValue: "lcd-" + tint.rawValue) { style.card = finish }
        else if style.card.display != nil { style.card = .none }
        var result = styleItems(ids: ids) { tile in
            guard tile.rim == nil, tile.field.supportsLcd, tile.rotary != true else { return }
            tile.appearance.lcdPanel = card.contains(tile) ? nil : tint
        }
        result.playerSkin = style
        return result
    }
}

/// One continuous display behind the track card, shared by preview and player.
/// Keep layer membership and individual overrides intact when the card is restyled.
public struct TrackDisplay: Sendable {
    public let backing: PlayerTile
    private let bounds: TrackCardBounds

    public init?(_ tiles: [PlayerTile], skin: PlayerSkin?) {
        guard let display = skin?.card.display, let card = TrackCardBounds(tiles) else { return nil }
        var area = PlayerTile(.title, card.x, card.y, card.right - card.x, card.bottom - card.y)
        area.appearance.lcdPanel = display
        backing = area
        bounds = card
    }

    public func contains(_ tile: PlayerTile) -> Bool { bounds.contains(tile) }

    public func face(_ tile: PlayerTile) -> PlayerTile {
        guard contains(tile), tile.lcd == nil, tile.rotary != true else { return tile.lcdFace }
        var copy = tile
        if tile.field.supportsLcd { copy.appearance.lcdPanel = backing.lcd }
        if tile.field.button {
            copy.buttonStyle = nil
            copy.buttonFinish = nil
            copy.keyArt = nil
            copy.appearance.buttonColor = nil
            copy.appearance.buttonIconColor = nil
            copy.backgroundTint = nil
            copy.backgroundOpacity = nil
            copy.borderWidth = nil
        }
        return copy.lcdFace
    }
}

public struct LcdEdge: Equatable, Sendable {
    public let x, y, right, bottom: Int
    public let shadow: Bool
    init(_ x: Int, _ y: Int, _ right: Int, _ bottom: Int, _ shadow: Bool) {
        self.x = x; self.y = y; self.right = right; self.bottom = bottom; self.shadow = shadow
    }
}

/// Only exterior edges get bevels, including T junctions and holes.
public func lcdEdges(_ tiles: [PlayerTile]) -> [LcdEdge] {
    var cells = [Bool](repeating: false, count: 30 * 40)
    for tile in tiles {
        for y in tile.y..<(tile.y + tile.h) where (0..<40).contains(y) {
            for x in tile.x..<(tile.x + tile.w) where (0..<30).contains(x) { cells[30 * y + x] = true }
        }
    }
    func filled(_ x: Int, _ y: Int) -> Bool {
        (0..<30).contains(x) && (0..<40).contains(y) && cells[y * 30 + x]
    }
    var edges: [LcdEdge] = []
    for y in 0..<40 {
        for x in 0..<30 where filled(x, y) {
            if !filled(x, y - 1) { edges.append(LcdEdge(x, y, x + 1, y, true)) }
            if !filled(x - 1, y) { edges.append(LcdEdge(x, y, x, y + 1, true)) }
            if !filled(x, y + 1) { edges.append(LcdEdge(x, y + 1, x + 1, y + 1, false)) }
            if !filled(x + 1, y) { edges.append(LcdEdge(x + 1, y, x + 1, y + 1, false)) }
        }
    }
    return edges
}
