import Foundation

public enum PlayerField: String, CaseIterable, Sendable {
    case artwork = "player-artwork"
    case fireplace = "player-fireplace", clock = "player-clock"
    public var ambient: Bool { self == .fireplace || self == .clock }
    case title = "player-title"
    case artist = "player-artist"
    case album = "player-album"
    case text = "player-text"
    case heading = "player-heading"
    case timeline = "player-timeline"
    case elapsed = "player-elapsed"
    case duration = "player-duration"
    case remaining = "player-remaining"
    case previous = "player-previous"
    case toggle = "player-toggle"
    case next = "player-next"
    case shuffle = "player-shuffle"
    case repeatMode = "player-repeat"
    case lyrics = "player-lyrics"
    case rating = "player-rating"
    case more = "player-more"
    case queue = "player-queue"
    case close = "player-close"
    case favorite = "player-favorite"
    case output = "player-output"
    case playlist = "player-playlist"
    case quality = "player-quality"
    case sleep = "player-sleep"
    case levels = "player-levels"
    case settings = "player-settings"
    case queuePanel = "player-queue-panel"
    case upNext = "player-up-next"
    case download = "player-download"
    case play = "player-play"
    case pause = "player-pause"
    case seek = "player-seek"
    case volume = "player-volume"
    case transport = "player-transport", modes = "player-modes", trackInfo = "player-track"
    public var children: [PlayerField] {
        switch self {
        case .transport: return [.previous, .toggle, .next]
        case .modes: return [.repeatMode, .shuffle]
        case .trackInfo: return [.title, .artist, .album]
        default: return []
        }
    }
    public var button: Bool { !ambient && !metadata && !adjustable && ![.artwork, .quality, .queuePanel].contains(self) }
    public var adjustable: Bool { progress || self == .volume }
    case trackRadio = "player-track-radio"
    public var progress: Bool { self == .timeline || self == .seek }
    public var title: String {
        switch self {
        case .transport: return "Playback controls"
        case .modes: return "Repeat and shuffle"
        case .trackInfo: return "Track details"
        case .clock: return "Clock"
        case .fireplace: return "Fireplace"
        case .artwork: return "Artwork"
        case .title: return "Track title"
        case .artist: return "Artist"
        case .album: return "Album"
        case .text: return "Custom text"
        case .heading: return "Player heading"
        case .timeline: return "Playback position"
        case .elapsed: return "Elapsed time"
        case .duration: return "Duration"
        case .remaining: return "Remaining time"
        case .previous: return "Previous"
        case .toggle: return "Play or pause"
        case .play: return "Play"
        case .pause: return "Pause"
        case .seek: return "Seek bar"
        case .volume: return "Volume"
        case .trackRadio: return "Track radio"
        case .next: return "Next"
        case .shuffle: return "Shuffle"
        case .repeatMode: return "Repeat"
        case .lyrics: return "Lyrics"
        case .rating: return "Rate & favorite"
        case .more: return "More"
        case .queue: return "Queue"
        case .close: return "Close player"
        case .favorite: return "Favorite"
        case .output: return "Audio output"
        case .playlist: return "Add to playlist"
        case .quality: return "Audio quality"
        case .sleep: return "Sleep timer"
        case .levels: return "Visuals"
        case .settings: return "Settings"
        case .queuePanel: return "Queue panel"
        case .upNext: return "Up next"
        case .download: return "Download"
        }
    }
    public var metadata: Bool {
        [.trackInfo, .title, .artist, .album, .text, .heading, .elapsed, .duration, .remaining].contains(self)
    }
}

public enum LyricsMode: String, Sendable, Codable {
    case artwork, sheet

    // Leave room for the larger focusable controls on Apple TV.
    public func fits(width: Int, height: Int, television: Bool) -> Bool {
        self == .artwork && width >= (television ? 480 : 220) && height >= (television ? 320 : 160)
    }
}

public enum InfoStyle: String, Codable, CaseIterable, Sendable { case plain, display, engraved, label, sleeve }

public enum MediaPreset: String, CaseIterable, Sendable {
    case cassette = "Cassette deck", pocket = "Pocket cassette", portable = "Portable cassette"
    case recorder = "Cassette recorder", studio = "Studio CD deck", clear = "Clear lid CD deck", disc = "Portable CD player"

    public var design: GridArtwork {
        var art = GridArtwork()
        art.behind = true
        switch self {
        case .cassette, .pocket, .portable, .recorder:
            art.style = "cassette"
            if self == .portable || self == .pocket { art.orientation = "vertical" }
            if self == .portable { art.cassette = "portable" }
            if self == .recorder { art.cassette = "deck" }
        case .studio, .clear, .disc:
            art.style = "cd"
            art.cd = self == .disc ? "portable" : "clear"
        }
        if [.pocket, .recorder, .studio].contains(self) { art.mediaLabel = "track" }
        return art
    }

    public var finish: PlayerFinish { [.portable, .recorder, .studio].contains(self) ? .silver : .graphite }
}

public enum DeckKeyStyle: String, Codable, CaseIterable, Sendable {
    case outline, deck, round, rocker, square, bar, piano, lit, keycap, glass, glassRound = "glass-round", recessed, push
}

public enum DeckKeyFinish: String, Codable, CaseIterable, Sendable {
    case silver, graphite, bronze, gold, black, pianoBlack = "piano-black"
    public var lightInk: Bool { self != .silver && self != .gold }
    public var face: Int {
        switch self {
        case .silver: return 0xd6d4ca
        case .graphite: return 0x424850
        case .bronze: return 0x8c553a
        case .gold: return 0xe8c57e
        case .black: return 0x212327
        case .pianoBlack: return 0x111216
        }
    }
}

public enum ClockFace: String, Codable, CaseIterable, Sendable {
    case modern, serif, mono, midnight, ivory, railway
    public var analog: Bool { [.midnight, .ivory, .railway].contains(self) }
}
public enum ClockHands: String, Codable, CaseIterable, Sendable { case baton, needle, sword }
public enum ClockFormat: String, Codable, CaseIterable, Sendable { case system, twelve, twentyFour = "twentyfour" }
public enum Decorations: String, Codable, CaseIterable, Sendable {
    case december, always, off
    public func visible(month: Int) -> Bool { self == .always || self == .december && month == 12 }
}

public enum TileAlign: String, CaseIterable, Sendable { case start, center, end }

public struct PlayerTile: Equatable, Sendable, Identifiable {
    public private(set) var field: PlayerField
    public var id: PlayerField { field }
    public var x, y, w, h: Int
    // The 1.8 heading and the optional button label are independent v3 fields.
    public var sectionTitle = ""
    public var customTitle: String? {
        let title = sectionTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        return title.isEmpty ? nil : title
    }
    public var displayTitle: String { customTitle ?? field.title }
    public var buttonLabel: String? {
        guard appearance.showLabel == true else { return nil }
        let name = appearance.labelName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return name.isEmpty ? displayTitle : name
    }
    public var heading: String? {
        guard field != .more, field != .lyrics, field != .upNext, customTitle != buttonLabel else { return nil }
        return customTitle
    }
    public var padding = 0, align = TileAlign.start, maxLines = 1
    public var iconSize: Int?
    public var preview = true
    public var playIcon = false
    public var knobOnly = false
    public var rotary: Bool? {
        didSet { if rotary != true { knobOnly = false } }
    }
    public var knobStyle: String?
    public var playerFinish: PlayerFinish?
    public var artwork = GridArtwork()
    public var appearance = TileAppearance()
    public var lyricsMode: LyricsMode?
    public var infoStyle: InfoStyle?
    public var buttonStyle: DeckKeyStyle?
    public var buttonFinish: DeckKeyFinish?
    public var clockFace: ClockFace?, hands: ClockHands?, clockFormat: ClockFormat?, seconds: Bool?
    public var decorations: Decorations?, still: Bool?, crackle: Bool?

    // Follow the listener's level, not the two changing deck gains in a crossfade.
    public func fireplaceVolume(rendering: Bool, localVolume: Int?) -> Float {
        guard field == .fireplace, still != true, crackle == true, rendering,
              let localVolume, (1...100).contains(localVolume) else { return 0 }
        return 0.22 * (Float(localVolume) / 100)
    }

    public var layer: Int {
        if field == .fireplace { return -2 }
        return field == .artwork && artwork.behind == true ? -1 : 0
    }
    public var backdrop: Bool { layer < 0 }
    // v3 stores only the two finishes. Infer the link without rewriting imported defaults.
    private var hardware: Bool { field == .artwork && (artwork.hasTransport || artwork.style == "turntable") }
    public var extendMaterial: PlayerFinish? {
        guard hardware else { return nil }
        if let value = artwork.finish, let material = PlayerFinish(rawValue: value), material.palette != nil {
            return material
        }
        return playerFinish?.palette == nil ? nil : playerFinish
    }
    public var finishLinked: Bool {
        hardware && playerFinish?.palette != nil && playerFinish?.rawValue == artwork.finish
    }

    public mutating func extendFinish(_ on: Bool) {
        guard let material = extendMaterial else { return }
        if on {
            playerFinish = material
            artwork.finish = material.rawValue
        } else if finishLinked {
            playerFinish = .theme
        }
    }

    public mutating func setBackground(_ finish: PlayerFinish) {
        if finishLinked && finish.palette != nil { artwork.finish = finish.rawValue }
        playerFinish = finish
    }

    public mutating func setArtworkFinish(_ finish: String?) {
        if finishLinked, let finish, let match = PlayerFinish(rawValue: finish), match != .frosted {
            playerFinish = match
        }
        artwork.finish = finish
    }

    public var showsFader: Bool { field.progress && rotary != true && timeline.style == .fader }
    public mutating func setSeekStyle(_ style: SeekStyle) {
        rotary = false
        timeline.seekStyle = style
    }

    public func keyStyle(_ art: GridArtwork?) -> DeckKeyStyle? {
        guard field.button else { return nil }
        if let style = buttonStyle ?? art?.defaultKey { return style }
        return appearance.buttonColor != nil || appearance.buttonIconColor != nil || appearance.showLabel == true ? .square : nil
    }
    public var knobSize: Int?
    public var diameter: Int { knobSize ?? iconSize ?? (field == .volume ? 48 : 38) }
    public var timeline = TimelineOptions()
    public var template = "{artist} · {album}"

    public init(_ field: PlayerField, _ x: Int, _ y: Int, _ w: Int, _ h: Int) {
        self.field = field
        self.x = x
        self.y = y
        self.w = w
        self.h = h
    }

    public var valid: Bool {
        guard field == .clock || (clockFace == nil && hands == nil && clockFormat == nil && seconds == nil),
              field == .fireplace || (decorations == nil && still == nil && crackle == nil),
              preview || field == .upNext else { return false }
        return (0..<30).contains(x) && (0..<40).contains(y) && (1...(30-x)).contains(w) && (1...(40-y)).contains(h)
            && (0...32).contains(padding) && (1...8).contains(maxLines) && template.utf16.count <= 512 && sectionTitle.utf16.count <= 64
            && (field == .trackInfo ? h : w) >= field.children.count
            && appearance.valid(field) && (field.metadata || infoStyle == nil)
            && (field.button || (buttonStyle == nil && buttonFinish == nil))
            && (lyricsMode == nil || field == .lyrics)
            && artwork.valid && (field == .artwork || (playerFinish == nil && artwork == GridArtwork()))
            && (!knobOnly || (field == .volume && rotary == true))
            && (field.adjustable || (rotary == nil && knobStyle == nil && knobSize == nil))
            && (knobStyle == nil || knobStyle == "listening-room") && (12...512).contains(diameter)
            && (field.progress || timeline == TimelineOptions())
            && (12...64).contains(iconSize ?? 24) && (!playIcon || [.toggle, .play, .pause, .transport].contains(field))
    }

    // Expand only for display. Editing and export keep the original grouped field.
    public var displayTiles: [Self] {
        let parts = field.children
        if parts.isEmpty { return [self] }
        let column = field == .trackInfo
        let span = column ? h : w
        return parts.enumerated().map { i, child in
            let start = span * i / parts.count
            let length = span * (i + 1) / parts.count - start
            var result = self
            result.field = child
            if i > 0 { result.sectionTitle = "" }
            if column { result.y += start; result.h = length }
            else { result.x += start; result.w = length; result.playIcon = playIcon && child == .toggle }
            return result
        }
    }

    public func overlaps(_ b: PlayerTile) -> Bool {
        x < b.x + b.w && b.x < x + w && y < b.y + b.h && b.y < y + h
    }

    public func dragged(dx: Int, dy: Int, resize: Bool) -> PlayerTile {
        guard valid else { return self }
        let horizontal = max(-30, min(30, dx)), vertical = max(-40, min(40, dy))
        var tile = self
        if resize {
            tile.w = min(30 - x, max(1, w + horizontal))
            tile.h = min(40 - y, max(1, h + vertical))
        } else {
            tile.x = min(30 - w, max(0, x + horizontal))
            tile.y = min(40 - h, max(0, y + vertical))
        }
        return tile
    }

    public func caption(title: String, artist: String, album: String, index: Int, count: Int) -> String {
        switch field {
        case .title: return title
        case .artist: return artist
        case .album: return album
        case .heading: return "Now Playing  ·  " + String(index + 1) + " / " + String(count)
        case .text:
            // Only substitute placeholders present in the template, never rescan tags in a track title.
            let values = ["{title}": title, "{artist}": artist, "{album}": album,
                          "{position}": String(index + 1), "{count}": String(count)]
            var rest = template[...]
            var result = ""
            while !rest.isEmpty {
                if let key = values.keys.first(where: { rest.hasPrefix($0) }) {
                    result += values[key] ?? ""
                    rest = rest.dropFirst(key.count)
                } else { result.append(rest.removeFirst()) }
            }
            return result
        default: return field.title
        }
    }
}

public struct PlayerGrid: Equatable, Sendable {
    public let tiles: [PlayerTile]
    private static let format = "droppedneedle-player-layout"
    private init(_ tiles: [PlayerTile]) { self.tiles = tiles }
    /// Keep a fallback transport for incomplete pairs and omit it for two dedicated keys.
    public var displayTiles: [PlayerTile] { tiles.flatMap(\.displayTiles) }
    private var hasToggle: Bool { item(.toggle) != nil || item(.transport) != nil }
    public var splitTransport: Bool { !hasToggle && item(.play) != nil && item(.pause) != nil }
    public var immersive: Bool {
        guard let tile = item(.fireplace) else { return false }
        return tile.w == 30 && tile.h == 40 && tile.padding == 0 && item(.close) != nil && item(.more) != nil
    }
    public var needsToggle: Bool { !hasToggle && !splitTransport }
    public var usesWaveform: Bool { tiles.contains { $0.field.progress && $0.rotary != true && $0.timeline.style == .waveform } }
    public func item(_ field: PlayerField) -> PlayerTile? { tiles.first { $0.field == field } }
    public func accepts(_ tile: PlayerTile) -> Bool {
        tile.valid && !tiles.contains {
            $0.field != tile.field && (tile.field.children.contains($0.field) || $0.field.children.contains(tile.field) ||
                (!$0.backdrop && !tile.backdrop && $0.overlaps(tile)))
        }
    }

    public func putting(_ tile: PlayerTile) -> Self? {
        guard accepts(tile) else { return nil }
        return Self(item(tile.field) == nil ? tiles + [tile] : tiles.map { $0.field == tile.field ? tile : $0 })
    }

    /// Only the editor may exchange two equal rectangles. Imports stay strict.
    public func placing(_ tile: PlayerTile) -> Self? {
        if let result = putting(tile) { return result }
        guard let old = item(tile.field), !old.backdrop, !tile.backdrop, old.w == tile.w, old.h == tile.h,
              var partner = tiles.first(where: {
                $0.field != tile.field && !$0.backdrop && $0.x == tile.x && $0.y == tile.y && $0.w == tile.w && $0.h == tile.h
              }) else { return nil }
        partner.x = old.x
        partner.y = old.y
        guard let result = Self(tiles.map { $0.field == partner.field ? partner : $0 }).putting(tile),
              result.accepts(partner) else { return nil }
        return result
    }

    public func removing(_ field: PlayerField) -> Self? {
        guard tiles.count > 1, item(field) != nil else { return nil }
        return Self(tiles.filter { $0.field != field })
    }

    public func canAdd(_ field: PlayerField) -> Bool {
        item(field) == nil && !tiles.contains { $0.field.children.contains(field) || field.children.contains($0.field) }
    }

    public func free(_ field: PlayerField, below: PlayerTile? = nil) -> PlayerTile? {
        guard canAdd(field) else { return nil }
        let size: (Int, Int)
        switch field {
        case .fireplace: return PlayerTile(field, 0, 0, 30, 40)
        case .clock: size = (8, 6)
        case .artwork: size = (16, 16)
        case .queuePanel: size = (12, 16)
        case .upNext: size = (18, 12)
        case .trackInfo: size = (16, 6)
        case .transport: size = (15, 5)
        case .timeline, .seek, .volume: size = (20, 4)
        default: size = field.metadata ? (14, 2) : (5, 4)
        }
        if let below {
            guard below.valid else { return nil }
            let tile = PlayerTile(field, below.x, below.y + below.h, below.w, size.1)
            return accepts(tile) ? tile : nil
        }
        for (w, h) in [size, (5, 3), (3, 2)] {
            for y in 0...(40-h) {
                for x in 0...(30-w) {
                    let tile = PlayerTile(field, x, y, w, h)
                    if accepts(tile) { return tile }
                }
            }
        }
        return nil
    }

    /// Propose a row below a shorter queue only when the grid has no free slot.
    /// The original grid, normal moves and imports keep strict overlap checks.
    public func suggestedItem(_ field: PlayerField) -> PlayerTile? {
        if let tile = free(field) { return tile }
        guard let queue = item(.queuePanel) else { return nil }
        let height: Int
        switch field {
        case .clock, .trackInfo: height = 6
        case .upNext, .artwork: height = 12
        default: height = field.metadata ? 3 : 5
        }
        let width = min(queue.w, field == .clock ? 8 : (field.button && field.children.isEmpty ? 5 : 15))
        let tile = PlayerTile(field, queue.x, queue.y + queue.h - height, width, height)
        return width >= 3 && adding(tile) != nil ? tile : nil
    }

    public func adding(_ tile: PlayerTile) -> Self? {
        guard canAdd(tile.field) else { return nil }
        if let result = putting(tile) { return result }
        guard tile.valid, var queue = item(.queuePanel) else { return nil }
        let remaining = tile.y - queue.y
        guard remaining >= 12, remaining * 2 >= queue.h,
              tile.x >= queue.x, tile.x + tile.w <= queue.x + queue.w,
              tile.y + tile.h <= queue.y + queue.h else { return nil }
        queue.h = remaining
        return putting(queue)?.putting(tile)
    }

    public func encode() throws -> Data {
        let sections = tiles.map { tile -> [String: Any] in
            var row: [String: Any] = ["id": tile.field.rawValue, "title": tile.sectionTitle, "preview": tile.preview,
                "grid": ["x": tile.x, "y": tile.y, "w": tile.w, "h": tile.h],
                "padding": tile.padding, "align": tile.align.rawValue, "maxLines": tile.maxLines]
            row["clockFace"] = tile.clockFace?.rawValue
            row["hands"] = tile.hands?.rawValue
            row["clockFormat"] = tile.clockFormat?.rawValue
            row["seconds"] = tile.seconds
            row["decorations"] = tile.decorations?.rawValue
            row["still"] = tile.still
            row["crackle"] = tile.crackle
            if tile.field == .text { row["template"] = tile.template }
            if let size = tile.iconSize { row["iconSize"] = size }
            if tile.playIcon { row["icon"] = "play" }
            row["playerFinish"] = tile.playerFinish?.rawValue
            tile.artwork.encode(into: &row)
            tile.appearance.encode(into: &row)
            row["infoStyle"] = tile.infoStyle?.rawValue
            row["buttonStyle"] = tile.buttonStyle?.rawValue
            row["buttonFinish"] = tile.buttonFinish?.rawValue
            row["lyricsMode"] = tile.lyricsMode?.rawValue
            row["rotary"] = tile.rotary
            row["knobStyle"] = tile.knobStyle
            row["knobSize"] = tile.knobSize
            row["seekStyle"] = tile.timeline.seekStyle?.rawValue
            row["showElapsed"] = tile.timeline.showElapsed
            row["showDuration"] = tile.timeline.showDuration
            row["showRemaining"] = tile.timeline.showRemaining
            return row
        }
        return try JSONSerialization.data(withJSONObject: ["format": Self.format, "version": tiles.contains { $0.field.ambient } ? 4 : 3, "sections": sections], options: [.sortedKeys])
    }

    private struct Layout: Decodable {
        let format: String, version: Int, sections: [Row]
        struct Row: Decodable {
            let id: String, title: String, preview: Bool, grid: [String: Int]
            let clockFace: ClockFace?, hands: ClockHands?, clockFormat: ClockFormat?, seconds: Bool?
            let decorations: Decorations?, still: Bool?, crackle: Bool?
            let infoStyle: InfoStyle?
            let buttonStyle: DeckKeyStyle?
            let buttonFinish: DeckKeyFinish?
            let playerFinish: PlayerFinish?
            let lyricsMode: LyricsMode?
            let rotary: Bool?, knobStyle: String?, knobSize: Int?
            let seekStyle: SeekStyle?
            let showElapsed, showDuration, showRemaining: Bool?
            let iconSize: Int?, icon: String?
            let padding: Int?, align: String?, maxLines: Int?, template: String?
        }
    }

    public static func decode(_ data: Data?) -> Self? {
        guard let data, data.count <= 65536,
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              root.count == 3, let rows = root["sections"] as? [[String: Any]],
              (1...PlayerField.allCases.count).contains(rows.count),
              let layout = try? JSONDecoder().decode(Layout.self, from: data),
              layout.format == format, [2, 3, 4].contains(layout.version) else { return nil }
        let keys: Set<String> = ["clockFace", "hands", "clockFormat", "seconds", "decorations", "still", "crackle", "infoStyle", "buttonStyle", "buttonFinish", "id", "title", "preview", "grid", "padding", "align", "maxLines", "template", "iconSize", "icon",
                                 "playerFinish", "lyricsMode", "rotary", "knobStyle", "knobSize", "seekStyle", "showElapsed", "showDuration", "showRemaining"]
        var grid = Self([])
        let scale = layout.version == 2 ? 2 : 1
        for (row, fields) in zip(layout.sections, rows) {
            guard keys.union(GridArtwork.keys).union(TileAppearance.keys).isSuperset(of: fields.keys), let artwork = GridArtwork(fields), !fields.values.contains(where: { $0 is NSNull }),
                  row.title.utf16.count <= 64, let field = PlayerField(rawValue: row.id), grid.item(field) == nil,
                  row.icon == nil || row.icon == "play",
                  row.template == nil || field == .text, let align = TileAlign(rawValue: row.align ?? "start"),
                  row.grid.count == 4, row.grid.values.allSatisfy({ (0...40).contains($0) }),
                  let x = row.grid["x"], let y = row.grid["y"], let w = row.grid["w"], let h = row.grid["h"] else { return nil }
            var tile = PlayerTile(field, x * scale, y * scale, w * scale, h * scale)
            tile.timeline = TimelineOptions(seekStyle: row.seekStyle, showElapsed: row.showElapsed,
                                            showDuration: row.showDuration, showRemaining: row.showRemaining)
            tile.playerFinish = row.playerFinish
            tile.artwork = artwork
            if !TileAppearance.keys.isDisjoint(with: fields.keys) {
                guard let bytes = try? JSONSerialization.data(withJSONObject: fields),
                      let appearance = try? JSONDecoder().decode(TileAppearance.self, from: bytes) else { return nil }
                tile.appearance = appearance
            }
            tile.infoStyle = row.infoStyle
            tile.buttonStyle = row.buttonStyle
            tile.buttonFinish = row.buttonFinish
            tile.lyricsMode = row.lyricsMode
            tile.preview = row.preview
            tile.sectionTitle = row.title
            tile.clockFace = row.clockFace
            tile.hands = row.hands
            tile.clockFormat = row.clockFormat
            tile.seconds = row.seconds
            tile.decorations = row.decorations
            tile.still = row.still
            tile.crackle = row.crackle
            tile.rotary = row.rotary
            tile.knobSize = row.knobSize
            tile.knobStyle = row.knobStyle
            tile.iconSize = row.iconSize
            tile.playIcon = row.icon != nil
            tile.padding = row.padding ?? 0
            tile.align = align
            tile.maxLines = row.maxLines ?? 1
            if let text = row.template { tile.template = text }
            guard let next = grid.putting(tile) else { return nil }
            grid = next
        }
        guard (layout.version == 4) == grid.tiles.contains(where: { $0.field.ambient }) else { return nil }
        return grid
    }

    public static func fireplace(wide: Bool) -> Self {
        var clock = PlayerTile(.clock, wide ? 19 : 10, wide ? 8 : 5, wide ? 4 : 10, 6)
        clock.clockFace = .serif
        let x = wide ? 9 : 1, step = wide ? 3 : 7, y = wide ? 33 : 32
        return Self([
            PlayerTile(.fireplace, 0, 0, 30, 40), clock,
            PlayerTile(.close, 1, 1, 4, 5), PlayerTile(.output, 25, 1, 4, 5),
            PlayerTile(.title, wide ? 7 : 2, wide ? 8 : 25, wide ? 12 : 26, wide ? 3 : 4),
            PlayerTile(.artist, wide ? 7 : 2, wide ? 11 : 29, wide ? 12 : 26, 3),
            PlayerTile(.transport, x, y, step * 3, wide ? 5 : 6), PlayerTile(.more, x + step * 3, y, step, wide ? 5 : 6)
        ].map { value in
            var tile = value
            if tile.field.button { tile.buttonStyle = .glassRound; tile.buttonFinish = .black }
            return tile
        })
    }

    public static func record(wide: Bool, halo: Bool) -> Self {
        var art = PlayerTile(.artwork, 0, 0, wide ? 16 : 30, wide ? 40 : 28)
        art.playerFinish = halo ? .graphite : .walnut
        art.artwork.style = "turntable"
        art.artwork.behind = true
        art.artwork.deckDesign = halo ? "halo" : "classic"
        var tiles = [art]
        let x = wide ? 16 : 0, y = wide ? 23 : 28
        let w = 30 - x
        func keys(_ fields: [PlayerField], _ top: Int, _ height: Int) {
            for (i, field) in fields.enumerated() {
                let start = i * w / fields.count
                var tile = PlayerTile(field, x + start, top, (i + 1) * w / fields.count - start, height)
                if field == .lyrics && !wide { tile.lyricsMode = .sheet }
                if [.previous, .toggle, .next].contains(field) { tile.buttonStyle = halo ? .glass : .glassRound }
                if field == .toggle && !halo { tile.buttonFinish = .gold }
                tiles.append(tile)
            }
        }
        keys([.close, .favorite, .lyrics, .queue, .output, .more], 0, wide ? 6 : 4)
        if wide { tiles.append(PlayerTile(.queuePanel, x, 6, w, 17)) }
        let left = wide ? 4 : 9, rows = wide ? 3 : 2
        var volume = PlayerTile(.volume, x, y, left, rows * 2)
        volume.rotary = !halo
        var title = PlayerTile(.title, x + left, y, w - left, rows)
        var artist = PlayerTile(.artist, x + left, y + rows, w - left, rows)
        title.infoStyle = halo ? .engraved : .sleeve
        artist.infoStyle = title.infoStyle
        title.align = .end
        artist.align = .end
        var timeline = PlayerTile(.timeline, x, y + 2 * rows, w, wide ? 5 : 3)
        timeline.timeline.seekStyle = halo ? .fader : .glow
        tiles += [volume, title, artist, timeline]
        keys([.shuffle, .previous, .toggle, .next, .repeatMode], wide ? 34 : 35, wide ? 6 : 5)
        return Self(tiles)
    }

    // The faceplate carries the transport. Compact windows and visual overrides use the fallback row.
    public static func deck(wide: Bool, disc: Bool) -> Self {
        deck(wide: wide, preset: disc ? .disc : .portable)
    }

    public static func deck(wide: Bool, preset: MediaPreset) -> Self {
        var art = PlayerTile(.artwork, 0, 0, wide ? 15 : 30, wide ? 40 : 24)
        art.playerFinish = preset.finish
        art.artwork = preset.design
        let tape = art.artwork.style == "cassette"
        let lettering: InfoStyle = preset == .disc ? .sleeve : .label
        let x = wide ? 16 : 1, w = wide ? 14 : 28, y = wide ? 0 : 24
        var tiles = [art, PlayerTile(.title, x, y, w, 3), PlayerTile(.artist, x, y + 3, w, 3),
                     PlayerTile(.timeline, x, y + 6, w, 4)]
        tiles[1].infoStyle = tape ? .display : lettering
        tiles[2].infoStyle = tape ? .engraved : lettering
        tiles[3].timeline.seekStyle = preset == .disc ? .lcd : .meter
        if wide { tiles.append(PlayerTile(.queuePanel, x, 10, w, 23)) }
        let actions: [PlayerField] = [.lyrics, .rating, .repeatMode, wide ? .shuffle : .queue, .output, .more]
        for (i, field) in actions.enumerated() {
            let left = i * w / actions.count
            tiles.append(PlayerTile(field, x + left, wide ? 33 : 34, (i + 1) * w / actions.count - left, wide ? 7 : 6))
        }
        return Self(tiles)
    }

    public static func dials(wide: Bool) -> Self {
        let left = wide ? 15 : 0, width = wide ? 15 : 30, top = wide ? 0 : 18
        let size = wide ? 7 : 14, height = wide ? 14 : 9
        var seek = PlayerTile(.seek, left, top + 6, size, height)
        seek.rotary = true
        seek.knobSize = 140
        var volume = PlayerTile(.volume, 30 - size, top + 6, size, height)
        volume.rotary = true
        volume.knobStyle = "listening-room"
        volume.knobSize = 140
        var tiles = [PlayerTile(.artwork, 0, wide ? 0 : 4, wide ? 14 : 30, wide ? 27 : 14),
                     PlayerTile(.title, left + 1, top, width - 2, 3),
                     PlayerTile(.artist, left + 1, top + 3, width - 2, 3), seek, volume]
        for (i, field) in [PlayerField.previous, .toggle, .next].enumerated() {
            tiles.append(PlayerTile(field, left + i * width / 3, top + 6 + height, width / 3, wide ? 8 : 7))
        }
        if wide {
            tiles += [PlayerTile(.queuePanel, 15, 28, 15, 12), PlayerTile(.more, 0, 27, 7, 7),
                      PlayerTile(.lyrics, 7, 27, 7, 7), PlayerTile(.repeatMode, 0, 34, 7, 6),
                      PlayerTile(.shuffle, 7, 34, 7, 6)]
        } else {
            tiles += [PlayerTile(.more, 0, 0, 15, 4), PlayerTile(.queue, 15, 0, 15, 4)]
        }
        return Self(tiles)
    }

    public static func separateKeys(wide: Bool) -> Self {
        var tiles: [PlayerTile] = wide ? [
            PlayerTile(.artwork, 0, 0, 13, 31), PlayerTile(.title, 0, 31, 13, 5),
            PlayerTile(.artist, 0, 36, 13, 4), PlayerTile(.queuePanel, 14, 0, 16, 20),
            PlayerTile(.seek, 14, 20, 16, 6)
        ] : [
            PlayerTile(.artwork, 0, 0, 30, 20), PlayerTile(.title, 1, 20, 28, 3),
            PlayerTile(.artist, 1, 23, 28, 2), PlayerTile(.seek, 1, 25, 28, 4)
        ]
        let x = wide ? 14 : 1, w = wide ? 4 : 7
        for (i, field) in [PlayerField.previous, .play, .pause, .next].enumerated() {
            tiles.append(PlayerTile(field, x + i*w, wide ? 26 : 29, w, wide ? 7 : 6))
        }
        let tools: [PlayerField] = [.trackRadio, .lyrics, wide ? .shuffle : .queue, .more]
        for (i, field) in tools.enumerated() {
            tiles.append(PlayerTile(field, x + i*w, wide ? 33 : 35, w, wide ? 7 : 5))
        }
        return Self(tiles)
    }

    public static func starter(wide: Bool, focus: Bool = false) -> Self {
        var tiles = [PlayerTile]()
        func put(_ field: PlayerField, _ x: Int, _ y: Int, _ w: Int, _ h: Int) {
            tiles.append(PlayerTile(field, x, y, w, h))
        }
        if wide {
            put(.artwork, 0, 0, 14, 24)
            put(.title, 0, 24, 14, 4)
            put(.artist, 0, 28, 14, 3)
            put(.timeline, 0, 31, 14, 4)
            put(.previous, 1, 35, 4, 5)
            put(.toggle, 5, 35, 4, 5)
            put(.next, 9, 35, 4, 5)
            put(.queuePanel, 15, 0, 15, focus ? 34 : 28)
            if !focus {
                put(.shuffle, 15, 28, 5, 6)
                put(.repeatMode, 20, 28, 5, 6)
                put(.rating, 25, 28, 5, 6)
            }
            put(.lyrics, 15, 34, 5, 6)
            put(.levels, 20, 34, 5, 6)
            put(.more, 25, 34, 5, 6)
        } else {
            put(.artwork, 0, 0, 30, focus ? 24 : 20)
            let y = focus ? 24 : 20
            put(.title, 1, y, 22, 2)
            put(.artist, 1, y + 2, 22, 2)
            put(.timeline, 1, y + 4, 28, 3)
            if focus {
                put(.more, 23, y, 6, 4)
                put(.previous, 6, 31, 6, 5)
                put(.toggle, 12, 31, 6, 5)
                put(.next, 18, 31, 6, 5)
                put(.lyrics, 0, 36, 15, 4)
                put(.queue, 15, 36, 15, 4)
            } else {
                put(.favorite, 23, y, 4, 4)
                put(.more, 27, y, 3, 4)
                put(.rating, 6, 27, 18, 4)
                put(.repeatMode, 0, 31, 6, 5)
                put(.previous, 6, 31, 6, 5)
                put(.toggle, 12, 31, 6, 5)
                put(.next, 18, 31, 6, 5)
                put(.shuffle, 24, 31, 6, 5)
                put(.lyrics, 2, 36, 6, 4)
                put(.output, 12, 36, 6, 4)
                put(.queue, 22, 36, 6, 4)
            }
        }
        return Self(tiles)
    }
}

public struct GridHistory: Sendable {
    public private(set) var grid: PlayerGrid
    private var past = [PlayerGrid](), future = [PlayerGrid]()
    public init(_ grid: PlayerGrid) { self.grid = grid }
    public var canUndo: Bool { !past.isEmpty }
    public var canRedo: Bool { !future.isEmpty }
    public mutating func edit(_ next: PlayerGrid) {
        guard next != grid else { return }
        past.append(grid)
        if past.count > 40 { past.removeFirst() }
        grid = next
        future.removeAll()
    }
    public mutating func undo() {
        guard let prior = past.popLast() else { return }
        future.append(grid)
        grid = prior
    }
    public mutating func redo() {
        guard let next = future.popLast() else { return }
        past.append(grid)
        grid = next
    }
}
