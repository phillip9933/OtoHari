import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

/// Skin choices are explicit and independent of the legacy artwork and finish settings.
/// A nil configuration is a legacy layout, including a Classic deck on a matching background.
public struct PlayerSkin: Sendable, Equatable {
    public enum Surface: String, CaseIterable, Codable, Sendable {
        case theme, walnut, silver, graphite, leather, paper, petrol, midnight
        public var palette: Palette? {
            switch self {
            case .theme: return nil
            case .walnut: return PlayerFinish.walnut.palette
            case .graphite: return PlayerFinish.graphite.palette
            case .silver: return PlayerFinish.silver.palette
            case .leather, .petrol: return Palette(0x082324, 0x153435, 0xfff5df, 0xe7d3b7, 0xffc66b)
            case .paper: return Palette(0xf5e8cc, 0xeadbbf, 0x092f2d, 0x43392c, 0x8c2911)
            case .midnight: return Palette(0x0d1220, 0x1c2130, 0xfaf8ff, 0xd7e5ef, 0x8ff1f0)
            }
        }
    }
    public enum Media: String, CaseIterable, Codable, Sendable {
        case original, realistic, tape, sleeve, meters, cd, spectrum, glass, desktop

        package var canPositionCover: Bool {
            switch self {
            case .realistic, .cd, .tape, .sleeve, .meters: return true
            default: return false
            }
        }
    }
    public enum Card: String, CaseIterable, Codable, Sendable {
        case none, paper, amber, frosted, petrol
        case lcdAmber = "lcd-amber", lcdGreen = "lcd-green", lcdCyan = "lcd-cyan", lcdSilver = "lcd-silver"
        public var display: LcdPanel? {
            guard rawValue.hasPrefix("lcd-") else { return nil }
            return LcdPanel(rawValue: String(rawValue.dropFirst(4)))
        }
        public var title: String {
            if let display { return "LCD · " + display.title }
            return rawValue.capitalized
        }
        public var palette: Palette? {
            switch self {
            case .none: return nil
            case .paper: return Surface.paper.palette
            case .amber: return Palette(0x18130f, 0x251c14, 0xffd78b, 0xe3b67a, 0xffb34c)
            case .frosted: return Surface.midnight.palette
            case .petrol: return Surface.petrol.palette
            case .lcdAmber, .lcdGreen, .lcdCyan, .lcdSilver: return display?.palette
            }
        }
    }
    public enum Keys: String, CaseIterable, Codable, Sendable {
        case original, silver, gold, graphite, ivory, piano, flat, glass
    }
    public enum Layer: String, CaseIterable, Codable, Sendable {
        case media, card, controls, shortcuts, background
        public var title: String {
            switch self {
            case .media: return "Artwork"
            case .card: return "Track card"
            case .controls: return "Playback buttons"
            case .shortcuts: return "Other items"
            case .background: return "Background"
            }
        }
    }
    public var surface: Surface
    public var media: Media
    public var card: Card
    public var keys: Keys
    public var center: Keys?
    public var spin = true
    public var lamp = true
    public var locks: Set<Layer> = []
    public var zoom = 100 { didSet { zoom = max(100, min(200, zoom)) } }
    /// Percentage of the *unused* source area, matching CSS background-position.
    /// A missing coordinate retains the original focus of each kind of artwork.
    public var cropX: Int? { didSet { cropX = cropX.map { max(0, min(100, $0)) } } }
    public var cropY: Int? { didSet { cropY = cropY.map { max(0, min(100, $0)) } } }
    public var focusX: Int { cropX ?? 50 }
    public var focusY: Int { cropY ?? (media == .tape ? 39 : 50) }

    /// The label and its editing mask use this same unit-square source rectangle.
    public func coverWindow(aspect: CGFloat = 1) -> CGRect {
        let ratio: CGFloat
        switch media {
        case .realistic, .cd: ratio = 1
        case .tape: ratio = 74.6 / 12
        default: ratio = aspect.isFinite && aspect > 0 ? aspect : 1
        }
        let scale = 100 / CGFloat(zoom)
        let width = min(1, ratio) * scale
        let height = min(1, 1 / ratio) * scale
        let x = (1 - width) * CGFloat(focusX) / 100
        let y = (1 - height) * CGFloat(focusY) / 100
        return CGRect(x: x, y: y, width: width, height: height)
    }

    // The sleeve or meter opening can differ from its grid tile after padding and headings.
    package func coverWindow(in opening: CGSize) -> CGRect {
        coverWindow(aspect: opening.height > 0 ? opening.width / opening.height : 1)
    }

    /// Place the square source so the selected window exactly fills the opening.
    package func coverImageFrame(in opening: CGSize) -> CGRect {
        let window = coverWindow(in: opening)
        let side = max(opening.width / window.width, opening.height / window.height)
        return CGRect(x: -window.minX * side, y: -window.minY * side, width: side, height: side)
    }

    /// Move in square source coordinates. Preserve any implicit focus on an untouched axis.
    package func movingCover(by offset: CGSize, side: CGFloat, in opening: CGSize) -> PlayerSkin {
        let window = coverWindow(in: opening)
        func moved(_ focus: Int, _ delta: CGFloat, _ extent: CGFloat) -> Int? {
            guard side > 0, extent < 1, delta.isFinite, delta != 0 else { return nil }
            let percentage = CGFloat(focus) + 100 * delta / (side * (1 - extent))
            let value = Int(min(100, max(0, percentage)).rounded())
            return value == focus ? nil : value
        }
        var copy = self
        if let x = moved(focusX, offset.width, window.width) { copy.cropX = x }
        if let y = moved(focusY, offset.height, window.height) { copy.cropY = y }
        return copy
    }

    public var depth = 3 { didSet { depth = max(0, min(5, depth)) } }

    public init(_ surface: Surface = .theme, _ media: Media = .original, _ card: Card = .none, _ keys: Keys = .original) {
        self.surface = surface
        self.media = media
        self.card = card
        self.keys = keys
    }

    public enum Preset: String, CaseIterable, Sendable {
        case studio = "Studio 33", tape = "Tape deck", sleeve = "Sleeve", hifi = "Hi-Fi", disc = "Discman"
        case afterglow = "Afterglow", glass = "Glass", desktop = "Desktop", remix = "Remix"
        /// Historical recipes remain readable, but only these are offered in the layout library.
        public static let featured: [Self] = [.studio, .tape]
        public var style: PlayerSkin {
            switch self {
            case .studio: return PlayerSkin(.walnut, .realistic, .paper, .silver)
            case .tape: return PlayerSkin(.petrol, .tape, .petrol, .piano)
            case .sleeve: return PlayerSkin(.paper, .sleeve, .none, .flat)
            case .hifi: return PlayerSkin(.graphite, .meters, .amber, .silver)
            case .disc: return PlayerSkin(.silver, .cd, .none, .graphite)
            case .afterglow: return PlayerSkin(.midnight, .spectrum, .amber, .graphite)
            case .glass: return PlayerSkin(.midnight, .glass, .frosted, .glass)
            case .desktop: return PlayerSkin(.graphite, .desktop, .amber, .piano)
            case .remix: return PlayerSkin(.leather, .meters, .paper, .gold)
            }
        }
    }

    public func face(for tile: PlayerTile) -> Keys {
        guard tile.field.skinLayer == .controls, !tile.individualKey else { return .original }
        return tile.field.centerKey ? center ?? keys : keys
    }

    // Keep default values out of compact QR codes. Unknown or malformed data must not be silently lost.
    var payload: [String: Any] {
        var result: [String: Any] = ["surface": surface.rawValue, "media": media.rawValue,
                                     "keys": keys.rawValue, "card": card.rawValue]
        if let center { result["center"] = center.rawValue }
        if !spin { result["spin"] = false }
        if !lamp { result["lamp"] = false }
        if zoom != 100 { result["zoom"] = zoom }
        if let cropX { result["cropX"] = cropX }
        if let cropY { result["cropY"] = cropY }
        if depth != 3 { result["depth"] = depth }
        if !locks.isEmpty { result["locks"] = locks.map(\.rawValue).sorted() }
        return result
    }

    private struct Wire: Decodable {
        let surface: Surface, media: Media, card: Card, keys: Keys
        let center: Keys?, zoom: Int?, depth: Int?, spin: Bool?, lamp: Bool?, locks: [Layer]?
        let cropX: Int?, cropY: Int?
    }
    init?(payload: Any?) {
        guard let object = payload as? [String: Any],
              Set(object.keys).isSubset(of: ["surface", "media", "card", "keys", "center", "zoom", "depth", "spin", "lamp", "locks", "cropX", "cropY"]),
              !object.values.contains(where: { $0 is NSNull }),
              let data = try? JSONSerialization.data(withJSONObject: object),
              let wire = try? JSONDecoder().decode(Wire.self, from: data),
              (100...200).contains(wire.zoom ?? 100), (0...5).contains(wire.depth ?? 3),
              (0...100).contains(wire.cropX ?? 50), (0...100).contains(wire.cropY ?? 50),
              Set(wire.locks ?? []).count == (wire.locks ?? []).count else { return nil }
        self.init(wire.surface, wire.media, wire.card, wire.keys)
        center = wire.center
        spin = wire.spin ?? true
        lamp = wire.lamp ?? true
        depth = wire.depth ?? 3
        zoom = wire.zoom ?? 100
        cropX = wire.cropX
        cropY = wire.cropY
        locks = Set(wire.locks ?? [])
    }
}

extension PlayerField {
    public var centerKey: Bool { self == .toggle || self == .play || self == .pause }
    public var skinLayer: PlayerSkin.Layer {
        switch self {
        case .artwork: return .media
        case .trackInfo, .title, .artist, .album, .favorite, .timeline, .seek: return .card
        case .transport, .previous, .toggle, .next, .play, .pause: return .controls
        case .fireplace: return .background
        default: return .shortcuts
        }
    }
}

public extension PlayerTile {
    var individualKey: Bool {
        keyArt != nil || appearance.customKey || appearance.buttonColor != nil || appearance.buttonIconColor != nil
    }

    func inheritsFinish(_ skin: PlayerSkin?) -> Bool {
        (skin?.face(for: self) ?? .original) != .original
    }
}

extension PlayerGrid {
    public var hasFinish: Bool {
        playerSkin != nil || item(.artwork)?.playerFinish != nil ||
            transportKeys.contains { $0.buttonStyle != nil || $0.buttonFinish != nil }
    }

    /// Choosing Theme explicitly clears the older artwork background.
    /// Opening an imported layout does not change that background.
    public func selectSurface(_ value: PlayerSkin.Surface) -> Self {
        var style = playerSkin ?? PlayerSkin()
        guard !style.locks.contains(.background) else { return self }
        var result = self
        if style.surface != value {
            style.surface = value
            result.playerSkin = style
        }
        guard value == .theme, item(.artwork)?.playerFinish != nil else { return result }
        return result.styleItems(ids: [PlayerField.artwork.rawValue]) { $0.playerFinish = nil }
    }

    public func applyingFinish(_ source: Self) -> Self {
        let existing = playerSkin ?? PlayerSkin()
        var destination = restyled(using: source.playerSkin ?? PlayerSkin())
        if destination.playerSkin == existing { destination.playerSkin = playerSkin }
        let art = source.item(.artwork)
        let ids = Set(transportKeys.map(\.id) + [PlayerField.artwork.rawValue])
        return destination.styleItems(ids: ids) { tile in
            if tile.field == .artwork {
                if !existing.locks.contains(.background) { tile.playerFinish = art?.playerFinish }
                return
            }
            guard !tile.individualKey, !tile.inheritsFinish(destination.playerSkin) else { return }
            let center = tile.field.centerKey || tile.field == .transport
            guard let match = source.item(tile.field) ?? source.item(.transport) ?? (center ? source.item(.toggle) : nil)
            else { return }
            tile.buttonStyle = match.buttonStyle ?? art?.artwork.defaultKey
            tile.buttonFinish = match.buttonFinish
        }
    }

    public func locked(_ field: PlayerField) -> Bool { playerSkin?.locks.contains(field.skinLayer) == true }

    /// Switch appearance without touching positions, captions, artwork or individually assigned controls.
    public func restyled(_ preset: PlayerSkin.Preset) -> Self {
        restyled(using: preset.style)
    }

    package func restyled(using finish: PlayerSkin) -> Self {
        var next = self
        var style = playerSkin ?? PlayerSkin()
        if !style.locks.contains(.background) { style.surface = finish.surface }
        if !style.locks.contains(.controls) { style.keys = finish.keys }
        next.playerSkin = style
        return next
    }
}

/// One private editing session. Each variant has independent, bounded undo, and only
/// the grid chosen by Use skin is committed to the enclosing layout editor.
package struct PlayerSkinDraft: Sendable {
    private struct Variant: Hashable, Sendable {
        let preset: PlayerSkin.Preset?
        let full: Bool
    }
    private let source: PlayerGrid
    private let wide: Bool
    private var history: [Variant: GridHistory] = [:]
    package var full = true
    package var selected: PlayerSkin.Preset?

    package init(_ source: PlayerGrid, wide: Bool, keepLayout: Bool = false) {
        self.full = !keepLayout
        self.source = source
        self.wide = wide
    }

    private var current: Variant { Variant(preset: selected, full: selected != nil && full) }

    package func sample(_ preset: PlayerSkin.Preset) -> PlayerGrid {
        let key = Variant(preset: preset, full: full)
        return history[key]?.grid ?? (full ? .template(preset, wide: wide) : source.restyled(preset))
    }

    private var active: GridHistory {
        history[current] ?? GridHistory(selected.map(sample) ?? source)
    }

    package var grid: PlayerGrid { active.grid }
    package var canUndo: Bool { active.canUndo }
    package var canRedo: Bool { active.canRedo }

    package mutating func edit(_ next: PlayerGrid) {
        var step = active
        step.edit(next)
        history[current] = step
    }
    package mutating func undo() { history[current]?.undo() }
    package mutating func redo() { history[current]?.redo() }
}
