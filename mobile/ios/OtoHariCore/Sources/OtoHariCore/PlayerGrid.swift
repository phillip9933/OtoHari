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
    case vu = "player-vu"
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
    public var button: Bool { !ambient && !metadata && !adjustable && ![.artwork, .quality, .queuePanel, .vu].contains(self) }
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
        case .vu: return "Stereo VU meter"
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

    case turntable = "Record player (1.8)", halo = "Halo turntable (1.8)"

    public var design: GridArtwork {
        var art = GridArtwork()
        art.behind = true
        switch self {
        case .cassette, .pocket, .portable, .recorder:
            art.style = "cassette"
            if self != .cassette {
                art.orientation = "vertical"
                art.mediaLabel = "track"
            }
            if self == .portable { art.cassette = "portable" }
            if self == .recorder { art.cassette = "deck" }
        case .studio, .clear, .disc:
            art.style = "cd"
            if self == .disc { art.cd = "portable" }
            if self == .studio { art.mediaLabel = "track" }
        case .turntable, .halo:
            art.style = "turntable"
            if self == .halo { art.deckDesign = "halo" }
        }
        switch self {
        case .pocket: art.finish = "berry"
        case .portable: art.finish = "cobalt"
        case .recorder, .studio: art.finish = "silver"
        case .clear: art.finish = "ivory"
        case .turntable: art.finish = "walnut"
        case .cassette, .disc, .halo: art.finish = "graphite"
        }
        return art
    }

    public var finish: PlayerFinish { self == .turntable ? .walnut : .graphite }

    fileprivate func styleTransport(_ tile: inout PlayerTile, fitted: Bool) {
        switch self {
        case .cassette, .pocket, .portable, .recorder:
            tile.buttonStyle = .piano
            tile.buttonFinish = .pianoBlack
        case .studio, .clear:
            tile.buttonStyle = .keycap
            tile.buttonFinish = .silver
        case .disc, .halo:
            tile.buttonStyle = self == .disc ? .recessed : .glass
            tile.buttonFinish = .black
        case .turntable:
            tile.buttonStyle = .glassRound
            tile.buttonFinish = .silver
        }
        if fitted {
            let horizontal = self == .disc || self == .halo
            tile.appearance.iconMode = "fill"
            tile.appearance.buttonOrientation = horizontal ? "horizontal" : "vertical"
            if !horizontal {
                tile.appearance.showLabel = true
                tile.appearance.labelName = tile.field == .toggle ? "PLAY / PAUSE" : tile.field == .previous ? "PREV" : "NEXT"
            }
        }
        guard tile.field == .toggle else { return }
        switch self {
        case .cassette, .pocket: tile.appearance.buttonColor = "#247976"
        case .portable: tile.appearance.buttonColor = "#c76722"
        case .recorder: tile.appearance.buttonColor = "#a32d25"
        case .studio: tile.appearance.buttonColor = "#335b70"
        case .clear: tile.appearance.buttonColor = "#9a4c35"
        case .disc, .turntable, .halo: break
        }
        if [.studio, .clear, .disc].contains(self) { tile.appearance.buttonIconColor = "#fff2d9" }
    }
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

public enum TileFontWeight: String, Codable, CaseIterable, Sendable {
    case regular, medium, semibold, bold, heavy

    public var title: String { rawValue.capitalized }
}

public enum TileVisibility: String, Codable, CaseIterable, Sendable {
    case always
    case whenPlaying
    case whenLyricsHidden
    case whenOnline

    public var title: String {
        switch self {
        case .always: return "Always"
        case .whenPlaying: return "When playing"
        case .whenLyricsHidden: return "When lyrics hidden"
        case .whenOnline: return "When online"
        }
    }

    public func isVisible(playing: Bool, lyricsVisible: Bool, online: Bool) -> Bool {
        switch self {
        case .always: return true
        case .whenPlaying: return playing
        case .whenLyricsHidden: return !lyricsVisible
        case .whenOnline: return online
        }
    }
}

public enum GridBackgroundTreatment: String, Codable, CaseIterable, Sendable {
    case theme
    case albumBlur
    case albumGradient
    case mesh
    case oledBlack

    public var title: String {
        switch self {
        case .theme: return "Theme"
        case .albumBlur: return "Album blur"
        case .albumGradient: return "Album gradient"
        case .mesh: return "Mesh"
        case .oledBlack: return "OLED black"
        }
    }
}

// The strings are part of the v3 layout format. Only the picker labels are localized.
package enum PlayerCaptionField: String, CaseIterable, Sendable {
    case title = "{title}", artist = "{artist}", album = "{album}"
    case position = "{position}", count = "{count}"
    case elapsed = "{elapsed}", duration = "{duration}", remaining = "{remaining}"

    package static let limit = 512

    package var label: InterfaceLabel {
        switch self {
        case .title: return .sortTrackTitle
        case .artist: return .miniArtist
        case .album: return .miniAlbum
        case .position: return .captionPosition
        case .count: return .sortTrackCount
        case .elapsed: return .captionElapsed
        case .duration: return .songLength
        case .remaining: return .captionRemaining
        }
    }

    // UIKit and 1.8 use UTF-16 offsets. Reject stale or partial character selections
    // without deleting any text. A remote without a selection appends the token.
    package func inserting(in template: String, replacing selection: NSRange? = nil) -> (text: String, caret: Int)? {
        let units = template.utf16
        let length = units.count
        let range = selection ?? NSRange(location: length, length: 0)
        guard range.location >= 0, range.location <= length, range.length >= 0,
              range.length <= length - range.location, length - range.length + rawValue.utf16.count <= Self.limit
        else { return nil }
        // Foundation can round a caret inside a surrogate pair down to the preceding character.
        let start = units.index(units.startIndex, offsetBy: range.location)
        let end = units.index(start, offsetBy: range.length)
        guard let lower = String.Index(start, within: template),
              let upper = String.Index(end, within: template) else { return nil }
        return (template.replacingCharacters(in: lower..<upper, with: rawValue), range.location + rawValue.utf16.count)
    }
}

public struct PlayerTile: Equatable, Sendable, Identifiable {
    fileprivate func rebound(_ next: PlayerField, action: PlayerTile?) -> Self {
        var copy = self
        copy.field = next
        copy.sectionTitle = action?.sectionTitle ?? ""
        copy.lyricsMode = action?.lyricsMode
        copy.appearance.labelName = action?.appearance.labelName
        copy.appearance.glyph = action?.appearance.glyph
        return copy
    }

    public private(set) var field: PlayerField
    // 1.8 preserves each caption's identity even if earlier captions are removed.
    fileprivate var numberedTextID: String?
    public var id: String { numberedTextID ?? field.rawValue }
    public var editorTitle: String {
        guard let numberedTextID else { return field.title }
        return "Custom text " + numberedTextID.dropFirst("player-text-".count)
    }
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
    public var keyArt, typeArt, rim: String?

    public func withPadding(_ value: Double) -> Self {
        guard (0...32).contains(value) else { return self }
        var tile = self
        tile.padding = Int(value)
        tile.appearance.fractionalPadding = value.rounded() == value ? nil : value
        return tile
    }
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

    // 4.7 Text & Curved Text controls
    public var fontWeight: TileFontWeight?
    public var letterSpacing: Double? {
        didSet {
            if let v = letterSpacing {
                let c = Self.clampLetterSpacing(v)
                if c != v { letterSpacing = c }
            }
        }
    }
    public var textShadow: Bool?
    public var textOutline: Bool?
    public var marquee: Bool?
    public var curveAngle: Double? {
        didSet {
            if let v = curveAngle {
                let c = Self.clampCurveAngle(v)
                if c != v { curveAngle = c }
            }
        }
    }
    public var curveRadius: Double? {
        didSet {
            if let v = curveRadius {
                let c = Self.clampCurveRadius(v)
                if c != v { curveRadius = c }
            }
        }
    }

    // 4.8 Symfonium-grade Box, Layer & Visibility controls
    public var cornerRadius: Double? {
        didSet {
            if let v = cornerRadius {
                let c = Self.clampCornerRadius(v)
                if c != v { cornerRadius = c }
            }
        }
    }
    public var backgroundTint: String?
    public var backgroundOpacity: Double? {
        didSet {
            if let v = backgroundOpacity {
                let c = Self.clampUnit(v)
                if c != v { backgroundOpacity = c }
            }
        }
    }
    public var borderWidth: Double? {
        didSet {
            if let v = borderWidth {
                let c = Self.clampBorderWidth(v)
                if c != v { borderWidth = c }
            }
        }
    }
    private var layerOrder: Int?
    // A standalone tile defaults to the legacy editor's range. A skin can use all 101 layers.
    public var zIndex: Int? {
        get { layerOrder }
        set { setZIndex(newValue, inSkin: false) }
    }

    public mutating func setZIndex(_ value: Int?, inSkin: Bool) {
        layerOrder = value.map { inSkin ? min(50, max(-50, $0)) : Self.clampZIndex($0) }
    }

    public var visibility: TileVisibility?

    public static func clampLetterSpacing(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return min(6, max(-1, value))
    }

    public static func clampCurveAngle(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return min(180, max(-180, value))
    }

    public static func clampCurveRadius(_ value: Double) -> Double {
        guard value.isFinite else { return 1 }
        return min(2.5, max(0.6, value))
    }

    public static func clampCornerRadius(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return min(48, max(0, value))
    }

    public static func clampBorderWidth(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return min(8, max(0, value))
    }

    public static func clampUnit(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return min(1, max(0, value))
    }

    public static func clampZIndex(_ value: Int) -> Int {
        min(20, max(-20, value))
    }

    public func isVisible(playing: Bool, lyricsVisible: Bool, online: Bool) -> Bool {
        (visibility ?? .always).isVisible(playing: playing, lyricsVisible: lyricsVisible, online: online)
    }

    public var hasCustomTextEffects: Bool {
        fontWeight != nil || letterSpacing != nil || textShadow == true ||
            textOutline == true || marquee == true || (curveAngle ?? 0) != 0
    }

    // Follow the listener's level, not the two changing deck gains in a crossfade.
    public func fireplaceVolume(rendering: Bool, localVolume: Int?) -> Float {
        guard field == .fireplace, still != true, crackle == true, rendering,
              let localVolume, (1...100).contains(localVolume) else { return 0 }
        return 0.22 * (Float(localVolume) / 100)
    }

    public var backdrop: Bool {
        field == .fireplace || (field == .artwork && artwork.behind == true)
    }
    public var layer: Int {
        if field == .fireplace { return -1000 }
        if field == .artwork && artwork.behind == true { return -999 }
        return zIndex ?? 0
    }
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
        if keyArt != nil { return buttonStyle ?? .push }
        if let style = buttonStyle ?? art?.defaultKey { return style }
        if appearance.buttonColor != nil || appearance.buttonIconColor != nil || appearance.customKey ||
            appearance.showLabel == true || (appearance.glyph != nil && appearance.glyph != "default") { return .square }
        return nil
    }
    public var knobSize: Int?
    public var diameter: Int { knobSize ?? iconSize ?? (field == .volume ? 48 : 38) }
    public var timeline = TimelineOptions()
    public var template = "{title} · {artist}"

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
        if let keyArt, !field.button || !LayoutStudio.keyArt.contains(keyArt) { return false }
        if let typeArt, !field.metadata || !LayoutStudio.typeArt.contains(typeArt) { return false }
        if let rim, !field.canFollowRim || !["above", "below"].contains(rim) { return false }
        if playIcon && appearance.glyph != nil { return false }
        return (0..<30).contains(x) && (0..<40).contains(y) && (1...(30-x)).contains(w) && (1...(40-y)).contains(h)
            && (0...32).contains(padding) && (0...8).contains(maxLines) && template.utf16.count <= PlayerCaptionField.limit && sectionTitle.utf16.count <= 64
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
            && (letterSpacing.map(\.isFinite) ?? true)
            && (curveAngle.map(\.isFinite) ?? true)
            && (curveRadius.map(\.isFinite) ?? true)
            && (cornerRadius.map(\.isFinite) ?? true)
            && (backgroundOpacity.map(\.isFinite) ?? true)
            && (borderWidth.map(\.isFinite) ?? true)
            && (backgroundTint.map(TileAppearance.validColor) ?? true)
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
            if column {
                result.y += start
                result.h = length
                if i > 0 {
                    result.appearance.showLabel = nil
                    result.appearance.labelName = nil
                    result.appearance.labelPosition = nil
                }
            } else {
                result.x += start
                result.w = length
                result.playIcon = playIcon && child == .toggle
            }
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

    public func caption(title: String, artist: String, album: String, index: Int, count: Int,
                        position: Double = 0, duration: Double = 0, moreUnknown: Bool = false) -> String {
        let countLabel = String(count) + (moreUnknown ? "+" : "")
        switch field {
        case .title: return title
        case .artist: return artist
        case .album: return album
        case .heading: return "Now Playing  ·  " + String(index + 1) + " / " + countLabel
        case .text:
            // Only evaluate fields in the template. Never rescan inserted music metadata.
            var rest = template[...]
            var result = ""
            while let brace = rest.firstIndex(of: "{") {
                result.append(contentsOf: rest[..<brace])
                rest = rest[brace...]
                guard let token = PlayerCaptionField.allCases.first(where: { rest.hasPrefix($0.rawValue) }) else {
                    result.append(rest.removeFirst())
                    continue
                }
                switch token {
                case .title: result += title
                case .artist: result += artist
                case .album: result += album
                case .position: result += String(index + 1)
                case .count: result += countLabel
                case .elapsed: result += TimelineOptions(showDuration: false).stamp(position: position, length: duration)
                case .duration: result += TimelineOptions(showElapsed: false).stamp(position: position, length: duration)
                case .remaining:
                    let left = TimelineOptions(showElapsed: false, showDuration: false, showRemaining: true)
                        .stamp(position: position, length: duration)
                    result += left.hasPrefix("−") ? String(left.dropFirst()) : left
                }
                rest = rest.dropFirst(token.rawValue.count)
            }
            result.append(contentsOf: rest)
            return result
        default: return field.title
        }
    }
}

public struct PlayerGrid: Equatable, Sendable {
    public let tiles: [PlayerTile]
    public var playerSkin: PlayerSkin?
    public var studio = LayoutStudio()
    public var backgroundTreatment: GridBackgroundTreatment?
    public var backdropDim: Double? {
        didSet {
            if let v = backdropDim {
                let c = Self.clampUnit(v)
                if c != v { backdropDim = c }
            }
        }
    }
    public var backdropBlur: Double? {
        didSet {
            if let v = backdropBlur {
                let c = Self.clampUnit(v)
                if c != v { backdropBlur = c }
            }
        }
    }
    // Compare against the saved or inherited layout, even when history began with a recovered draft.
    package func draft(ifChangedFrom baseline: Self) -> Self? {
        self == baseline ? nil : self
    }

    private static let format = "droppedneedle-player-layout"
    private init(_ tiles: [PlayerTile], backgroundTreatment: GridBackgroundTreatment? = nil, backdropDim: Double? = nil, backdropBlur: Double? = nil) {
        self.tiles = tiles
        self.backgroundTreatment = backgroundTreatment
        self.backdropDim = backdropDim.map(Self.clampUnit)
        self.backdropBlur = backdropBlur.map(Self.clampUnit)
    }
    public func withLcd(_ tint: LcdPanel?, ids: Set<String>? = nil) -> Self {
        styleItems(ids: ids ?? Set(tiles.map(\.id))) { tile in
            guard tile.rim == nil, tile.field.supportsLcd, tile.rotary != true else { return }
            tile.appearance.lcdPanel = tint
        }
    }

    func replacing(tiles: [PlayerTile]) -> Self {
        var result = Self(tiles, backgroundTreatment: backgroundTreatment, backdropDim: backdropDim, backdropBlur: backdropBlur)
        result.playerSkin = playerSkin
        result.studio = studio
        return result
    }
    public static func clampUnit(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        return min(1, max(0, value))
    }
    public var displayTiles: [PlayerTile] { tiles.flatMap(\.displayTiles) }
    private var hasToggle: Bool { item(.toggle) != nil || item(.transport) != nil }
    public var splitTransport: Bool { !hasToggle && item(.play) != nil && item(.pause) != nil }
    public var immersive: Bool {
        guard let tile = item(.fireplace) else { return false }
        return tile.w == 30 && tile.h == 40 && tile.padding == 0
    }
    /// A full-bleed fireplace can intentionally have no controls at all.
    public var needsToggle: Bool { !immersive && !hasToggle && !splitTransport }

    /// Visible housing inside a full-grid backdrop. Leave the tile and its edit handles intact.
    public struct DeckWindow: Equatable, Sendable {
        public let left, top, right, bottom: Int
        public let vertical, cropped: Bool
    }

    public var deckWindow: DeckWindow? {
        guard let art = item(.artwork), art.backdrop, art.w == 30, art.h == 40,
              let toggle = item(.toggle) else { return nil }
        let tape = art.artwork.style == "cassette", cd = art.artwork.style == "cd"
        let halo = art.artwork.deckDesign == "halo" && art.artwork.style == "turntable"
        guard tape || cd || halo else { return nil }
        let vertical = tape && art.artwork.vertical
        func region(_ left: Int, _ top: Int, _ right: Int, _ bottom: Int) -> DeckWindow {
            DeckWindow(left: left, top: top, right: right, bottom: bottom, vertical: vertical, cropped: !halo)
        }
        if item(.queuePanel)?.x == 18 && toggle.y == 32 { return region(3, 1, 16, 21) }
        if vertical && toggle.x == 23 && toggle.y == 5 { return region(1, 5, 22, 29) }
        if tape && toggle.y == 31 { return region(0, 6, 30, 21) }
        if cd && toggle.y == 23 { return region(0, 8, 30, 23) }
        if cd && toggle.y == 31 { return region(0, 4, 30, 24) }
        if halo && toggle.y == 35 { return region(0, 5, 30, 27) }
        return nil
    }
    public var usesWaveform: Bool { tiles.contains { $0.field.progress && $0.rotary != true && $0.lcd == nil && $0.timeline.style == .waveform } }
    public func item(_ field: PlayerField) -> PlayerTile? { tiles.first { $0.field == field } }
    public func item(id: String) -> PlayerTile? { tiles.first { $0.id == id } }
    public func accepts(_ tile: PlayerTile) -> Bool {
        if let rim = tile.rim, item(.artwork) == nil || tiles.contains(where: { $0.id != tile.id && $0.rim == rim }) { return false }
        return tile.valid && !tiles.contains {
            $0.id != tile.id && (tile.field.children.contains($0.field) || $0.field.children.contains(tile.field) ||
                (!$0.backdrop && !tile.backdrop && $0.overlaps(tile)))
        }
    }

    public func putting(_ tile: PlayerTile) -> Self? {
        guard accepts(tile) else { return nil }
        return replacing(tiles: item(id: tile.id) == nil ? tiles + [tile] : tiles.map { $0.id == tile.id ? tile : $0 })
    }

    // Geometry and key finish stay on the slot. Move labels with their actions.
    package static let shortcutFields: [PlayerField] = [.favorite, .lyrics, .playlist,
        .queue, .output, .download, .sleep, .trackRadio, .levels, .settings, .shuffle, .repeatMode]

    package var shortcuts: [PlayerTile] {
        tiles.filter { Self.shortcutFields.contains($0.field) }.sorted { ($0.y, $0.x) < ($1.y, $1.x) }
    }

    package func changingShortcut(from: PlayerField, to: PlayerField) -> Self? {
        guard let source = item(from), Self.shortcutFields.contains(from), Self.shortcutFields.contains(to),
              !locked(from), !locked(to), !tiles.contains(where: { $0.field.children.contains(to) }) else { return nil }
        if from == to { return self }
        let other = item(to)
        let result = tiles.map { tile in
            if tile.field == from { return tile.rebound(to, action: other) }
            if tile.field == to { return tile.rebound(from, action: source) }
            return tile
        }
        guard result.allSatisfy({ $0.valid }) else { return nil }
        var next = replacing(tiles: result)
        next.studio.remap { $0 == from.rawValue ? to.rawValue : $0 == to.rawValue ? from.rawValue : $0 }
        return next
    }

    func layerIDs(_ layer: PlayerSkin.Layer) -> Set<String> {
        Set(tiles.filter { $0.field.skinLayer == layer }.map(\.id))
    }

    public func moving(_ layer: PlayerSkin.Layer, dx: Int, dy: Int) -> Self? {
        moveItems(ids: layerIDs(layer), dx: dx, dy: dy)
    }

    /// Only the editor may exchange two equal rectangles. Imports stay strict.
    public func placing(_ tile: PlayerTile) -> Self? {
        guard !locked(tile.field) else { return nil }
        if let result = putting(tile) { return result }
        guard let old = item(id: tile.id), !old.backdrop, !tile.backdrop, old.w == tile.w, old.h == tile.h,
              var partner = tiles.first(where: {
                $0.id != tile.id && !$0.backdrop && $0.x == tile.x && $0.y == tile.y && $0.w == tile.w && $0.h == tile.h
              }), !locked(partner.field) else { return nil }
        partner.x = old.x
        partner.y = old.y
        guard let result = replacing(tiles: tiles.map { $0.id == partner.id ? partner : $0 }).putting(tile),
              result.accepts(partner) else { return nil }
        return result
    }

    public func removing(_ field: PlayerField) -> Self? { removing(id: field.rawValue) }

    public func removing(id: String) -> Self? {
        guard tiles.count > 1, let tile = item(id: id), !locked(tile.field) else { return nil }
        let removingArt = tile.field == .artwork
        if removingArt && tiles.contains(where: { $0.rim != nil && locked($0.field) }) { return nil }
        var remaining = tiles.filter { $0.id != id }
        if removingArt {
            for index in remaining.indices { remaining[index].rim = nil }
        }
        var next = replacing(tiles: remaining)
        next.studio.remap { $0 == id ? nil : $0 }
        return next
    }

    public func newTile(_ field: PlayerField) -> PlayerTile {
        var tile = PlayerTile(field, 0, 0, 5, 3)
        guard field == .text, item(id: field.rawValue) != nil else { return tile }
        let used = Set(tiles.map(\.id))
        var n = 2
        while used.contains("player-text-\(n)") { n += 1 }
        tile.numberedTextID = "player-text-\(n)"
        return tile
    }

    public func canAdd(_ field: PlayerField) -> Bool {
        guard !locked(field) else { return false }
        return field == .text || item(field) == nil && !tiles.contains { $0.field.children.contains(field) || field.children.contains($0.field) }
    }

    public func free(_ field: PlayerField, below: PlayerTile? = nil) -> PlayerTile? {
        guard canAdd(field) else { return nil }
        let size: (Int, Int)
        switch field {
        case .fireplace: return PlayerTile(field, 0, 0, 30, 40)
        case .clock: size = (8, 6)
        case .vu: size = (18, 6)
        case .artwork: size = (16, 16)
        case .queuePanel: size = (12, 16)
        case .upNext: size = (18, 12)
        case .trackInfo: size = (16, 6)
        case .transport: size = (15, 5)
        case .timeline, .seek, .volume: size = (20, 4)
        default: size = field.metadata ? (14, 2) : (5, 4)
        }
        var tile = newTile(field)
        if let below {
            guard below.valid else { return nil }
            (tile.x, tile.y, tile.w, tile.h) = (below.x, below.y + below.h, below.w, size.1)
            return accepts(tile) ? tile : nil
        }
        for (w, h) in [size, (5, 3), (3, 2)] {
            for y in 0...(40-h) {
                for x in 0...(30-w) {
                    (tile.x, tile.y, tile.w, tile.h) = (x, y, w, h)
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
        case .clock, .trackInfo, .vu: height = 6
        case .upNext, .artwork: height = 12
        default: height = field.metadata ? 3 : 5
        }
        let preferred = field == .clock ? 8 : (field.button && field.children.isEmpty ? 5 : 15)
        let width = min(queue.w, field == .vu ? 18 : preferred)
        var tile = newTile(field)
        (tile.x, tile.y, tile.w, tile.h) = (queue.x, queue.y + queue.h - height, width, height)
        return width >= 3 && adding(tile) != nil ? tile : nil
    }

    public func adding(_ tile: PlayerTile) -> Self? {
        guard canAdd(tile.field), item(id: tile.id) == nil else { return nil }
        if let result = putting(tile) { return result }
        guard tile.valid, !locked(.queuePanel), var queue = item(.queuePanel) else { return nil }
        let remaining = tile.y - queue.y
        guard remaining >= 12, remaining * 2 >= queue.h,
              tile.x >= queue.x, tile.x + tile.w <= queue.x + queue.w,
              tile.y + tile.h <= queue.y + queue.h else { return nil }
        queue.h = remaining
        return putting(queue)?.putting(tile)
    }

    public func encode() throws -> Data {
        guard studio.valid(tiles) else { throw CocoaError(.propertyListWriteInvalid) }
        let version = usesStudio ? 6 : playerSkin != nil ? 5 : tiles.contains { $0.field.ambient } ? 4 : 3
        let sections = tiles.map { tile -> [String: Any] in
            var row: [String: Any] = ["id": tile.id, "title": tile.sectionTitle, "preview": tile.preview,
                "grid": ["x": tile.x, "y": tile.y, "w": tile.w, "h": tile.h],
                "padding": tile.appearance.fractionalPadding ?? Double(tile.padding), "align": tile.align.rawValue, "maxLines": tile.maxLines]
            row["keyArt"] = tile.keyArt
            row["typeArt"] = tile.typeArt
            row["rim"] = tile.rim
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
            row["fontWeight"] = tile.fontWeight?.rawValue
            row["letterSpacing"] = tile.letterSpacing
            row["textShadow"] = tile.textShadow
            row["textOutline"] = tile.textOutline
            row["marquee"] = tile.marquee
            row["curveAngle"] = tile.curveAngle
            row["curveRadius"] = tile.curveRadius
            row["cornerRadius"] = tile.cornerRadius
            row["backgroundTint"] = tile.backgroundTint
            if version >= 5 {
                row["backgroundOpacity"] = tile.backgroundOpacity.map { Int(($0 * 100).rounded()) }
                row["zIndex"] = tile.zIndex
            } else {
                row["backgroundOpacity"] = tile.backgroundOpacity
                row["zIndex"] = tile.zIndex.map(PlayerTile.clampZIndex)
            }
            row["borderWidth"] = tile.borderWidth
            row["visibility"] = tile.visibility?.rawValue
            return row
        }
        var payload: [String: Any] = ["format": Self.format, "version": version, "sections": sections]
        if let backgroundTreatment { payload["backgroundTreatment"] = backgroundTreatment.rawValue }
        if let playerSkin { payload["skin"] = playerSkin.payload }
        if studio != LayoutStudio() { payload["studio"] = studio.payload }
        if version >= 5 {
            // v5 and Studio exchange integral percentages. Preserve the legacy unit scale.
            if let backdropDim { payload["backdropDim"] = Int((backdropDim * 100).rounded()) }
            if let backdropBlur { payload["backdropBlur"] = Int((backdropBlur * 100).rounded()) }
        } else {
            if let backdropDim { payload["backdropDim"] = Self.clampUnit(backdropDim) }
            if let backdropBlur { payload["backdropBlur"] = Self.clampUnit(backdropBlur) }
        }
        return try JSONSerialization.data(withJSONObject: payload, options: [.sortedKeys])
    }

    private struct Layout: Decodable {
        let format: String, version: Int, sections: [Row]
        let backgroundTreatment: GridBackgroundTreatment?
        let backdropDim: Double?
        let backdropBlur: Double?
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
            let padding: Double?, align: String?, maxLines: Int?, template: String?
            let keyArt: String?, typeArt: String?, rim: String?, customKey: Bool?
            let fontWeight: TileFontWeight?
            let letterSpacing: Double?
            let textShadow: Bool?, textOutline: Bool?, marquee: Bool?
            let curveAngle: Double?, curveRadius: Double?
            let cornerRadius: Double?, backgroundTint: String?, backgroundOpacity: Double?, borderWidth: Double?
            let zIndex: Int?
            let visibility: TileVisibility?
        }
    }

    public static func decode(_ data: Data?) -> Self? { decode(data, importWeb: false) }

    /// The old Community editor wrote a few display options in otherwise v3
    /// files. Allow that upgrade only during an explicit file or QR import.
    static func importLayout(_ data: Data) -> Self? { decode(data, importWeb: true) }

    private static func decode(_ data: Data?, importWeb: Bool) -> Self? {
        func validPercentage(_ value: Double?) -> Bool {
            guard let value else { return true }
            return (0...100).contains(value) && value.rounded() == value
        }
        let allowedRootKeys: Set<String> = ["format", "version", "sections", "backgroundTreatment", "backdropDim", "backdropBlur", "skin", "studio"]
        guard let data, data.count <= 65536,
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              Set(root.keys).isSubset(of: allowedRootKeys),
              root["format"] != nil, root["version"] != nil, root["sections"] != nil,
              !root.values.contains(where: { $0 is NSNull }),
              let rows = root["sections"] as? [[String: Any]],
              (1...(30 * 40 + 2)).contains(rows.count),
              let layout = try? JSONDecoder().decode(Layout.self, from: data),
              layout.format == format, (2...6).contains(layout.version),
              layout.version == 6 || ((layout.version == 5) == (root["skin"] != nil) && root["studio"] == nil),
              layout.backdropDim.map(\.isFinite) ?? true,
              layout.backdropBlur.map(\.isFinite) ?? true else { return nil }
        let keys: Set<String> = ["keyArt", "typeArt", "rim", "clockFace", "hands", "clockFormat", "seconds", "decorations", "still", "crackle", "infoStyle", "buttonStyle", "buttonFinish", "id", "title", "preview", "grid", "padding", "align", "maxLines", "template", "iconSize", "icon",
                                 "playerFinish", "lyricsMode", "rotary", "knobStyle", "knobSize", "seekStyle", "showElapsed", "showDuration", "showRemaining",
                                 "fontWeight", "letterSpacing", "textShadow", "textOutline", "marquee", "curveAngle", "curveRadius",
                                 "cornerRadius", "backgroundTint", "backgroundOpacity", "borderWidth", "zIndex", "visibility"]
        var grid = Self([], backgroundTreatment: layout.backgroundTreatment, backdropDim: layout.backdropDim, backdropBlur: layout.backdropBlur)
        if layout.version >= 5 {
            guard validPercentage(layout.backdropDim), validPercentage(layout.backdropBlur) else { return nil }
            grid.backdropDim = layout.backdropDim.map { $0 / 100 }
            grid.backdropBlur = layout.backdropBlur.map { $0 / 100 }
        }
        if let skin = root["skin"] {
            guard let style = PlayerSkin(payload: skin) else { return nil }
            grid.playerSkin = style
        }
        if let studio = root["studio"] {
            guard let controls = LayoutStudio(payload: studio) else { return nil }
            grid.studio = controls
        }
        var items: [PlayerTile] = []
        var ids: Set<String> = []
        let allowedKeys = keys.union(GridArtwork.keys).union(TileAppearance.keys)
        let scale = layout.version == 2 ? 2 : 1
        for (row, fields) in zip(layout.sections, rows) {
            let numbered = row.id.hasPrefix("player-text-")
            if numbered {
                let suffix = row.id.dropFirst("player-text-".count)
                guard !suffix.isEmpty, suffix.first != "0", suffix != "1",
                      suffix.utf8.allSatisfy({ (48...57).contains($0) }) else { return nil }
            }
            guard allowedKeys.isSuperset(of: fields.keys), let artwork = GridArtwork(fields), !fields.values.contains(where: { $0 is NSNull }),
                  row.title.utf16.count <= 64, let field = PlayerField(rawValue: numbered ? "player-text" : row.id),
                  field != .vu || layout.version >= 3,
                  ids.insert(row.id).inserted,
                  (0...32).contains(row.padding ?? 0), row.customKey != false,
                  row.template == nil || field == .text, let align = TileAlign(rawValue: row.align ?? "start"),
                  row.grid.count == 4, row.grid.values.allSatisfy({ (0...40).contains($0) }),
                  (row.letterSpacing.map(\.isFinite) ?? true),
                  (row.curveAngle.map(\.isFinite) ?? true),
                  (row.curveRadius.map(\.isFinite) ?? true),
                  (row.cornerRadius.map(\.isFinite) ?? true),
                  (row.backgroundOpacity.map(\.isFinite) ?? true),
                  (row.borderWidth.map(\.isFinite) ?? true),
                  let x = row.grid["x"], let y = row.grid["y"], let w = row.grid["w"], let h = row.grid["h"] else { return nil }
            var tile = PlayerTile(field, x * scale, y * scale, w * scale, h * scale)
            if numbered { tile.numberedTextID = row.id }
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
            tile.keyArt = row.keyArt
            tile.typeArt = row.typeArt
            tile.rim = row.rim
            tile.appearance.customKey = row.customKey == true
            if row.icon == "play" && (field.centerKey || field == .transport) { tile.playIcon = true }
            else { tile.appearance.glyph = row.icon }
            tile = tile.withPadding(row.padding ?? 0)
            tile.align = align
            tile.maxLines = row.maxLines ?? (layout.version == 3 && field.metadata ? 0 : 1)
            tile.fontWeight = row.fontWeight
            tile.letterSpacing = row.letterSpacing.map(PlayerTile.clampLetterSpacing)
            tile.textShadow = row.textShadow
            tile.textOutline = row.textOutline
            tile.marquee = row.marquee
            tile.curveAngle = row.curveAngle.map(PlayerTile.clampCurveAngle)
            tile.curveRadius = row.curveRadius.map(PlayerTile.clampCurveRadius)
            tile.cornerRadius = row.cornerRadius.map(PlayerTile.clampCornerRadius)
            tile.backgroundTint = row.backgroundTint
            if layout.version >= 5 {
                guard validPercentage(row.backgroundOpacity), (-50...50).contains(row.zIndex ?? 0) else { return nil }
                if layout.version == 6, let width = row.borderWidth,
                   !(0...8).contains(width) || width.truncatingRemainder(dividingBy: 0.5) != 0 { return nil }
                tile.backgroundOpacity = row.backgroundOpacity.map { $0 / 100 }
                tile.setZIndex(row.zIndex, inSkin: true)
            } else {
                tile.backgroundOpacity = row.backgroundOpacity
                tile.zIndex = row.zIndex
            }
            tile.borderWidth = row.borderWidth.map(PlayerTile.clampBorderWidth)
            tile.visibility = row.visibility
            if let text = row.template { tile.template = text }
            guard tile.valid else { return nil }
            items.append(tile)
        }
        // Rim text can precede its artwork in the drawing order.
        grid = grid.replacing(tiles: items)
        let upgrade = importWeb && layout.version == 3 && !items.contains {
            $0.keyArt != nil || $0.typeArt != nil || $0.rim != nil || $0.appearance.customKey
        }
        guard upgrade || (layout.version == 6) == grid.usesStudio,
              layout.version >= 5 || (layout.version == 4) == items.contains(where: { $0.field.ambient }),
              grid.studio.valid(items), items.allSatisfy(grid.accepts) else { return nil }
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

    // Store skin edits in existing v3 fields so each item stays editable and shareable.
    public var transportKeys: [PlayerTile] {
        tiles.filter { [.transport, .previous, .toggle, .play, .pause, .next].contains($0.field) }
    }

    public func skin(material: PlayerFinish? = nil, keys: DeckKeyFinish? = nil,
                     shape: DeckKeyStyle? = nil, text: InfoStyle? = nil) -> Self {
        let controls = Set(transportKeys.map(\.id))
        return replacing(tiles: tiles.map { original in
            var tile = original
            if let material, tile.field == .artwork { tile.setBackground(material) }
            if controls.contains(tile.id) {
                if let keys {
                    tile.buttonFinish = keys
                    if tile.buttonStyle == nil { tile.buttonStyle = .round }
                }
                if let shape { tile.buttonStyle = shape }
            }
            if let text, [.title, .artist, .album, .trackInfo].contains(tile.field) { tile.infoStyle = text }
            return tile
        })
    }

    public static func template(_ preset: PlayerSkin.Preset, wide: Bool) -> Self {
        var grid = Self(studio(wide: wide).tiles.map { tile in
            var part = tile
            if tile.field == .artwork {
                part.artwork = GridArtwork()
                part.artwork.style = "cover"
                part.playerFinish = nil
            }
            if tile.field == .favorite { part.x -= 1 }
            if tile.field == .title || tile.field == .artist { part.w -= 1 }
            if !wide {
                switch tile.field {
                case .shuffle: part.w = 4
                case .previous: part.x = 4; part.w = 7
                case .toggle: part.x = 11; part.w = 8
                case .next: part.x = 19; part.w = 7
                case .repeatMode: part.x = 26; part.w = 4
                default: break
                }
            }
            if tile.field.skinLayer == .controls {
                part.padding = tile.field.centerKey ? 0 : 5
                part.buttonStyle = nil
                part.buttonFinish = nil
            }
            return part
        })
        grid.playerSkin = preset.style
        return grid
    }

    public static func studio(wide: Bool) -> Self {
        let x = wide ? 16 : 0, y = wide ? 13 : 21, line = wide ? 4 : 2
        let w = 30 - x, top = wide ? 26 : 29, tools = wide ? 34 : 35
        var art = PlayerTile(.artwork, 0, 0, wide ? 16 : 30, wide ? 40 : y)
        art.playerFinish = .walnut
        art.artwork.style = "turntable"
        art.artwork.deckDesign = "classic"
        art.artwork.finish = "walnut"
        var tiles = [art]
        if wide { tiles.append(PlayerTile(.queuePanel, x, 0, w, y)) }
        var title = PlayerTile(.title, x + 1, y, w - 5, line)
        title.infoStyle = .sleeve
        title.appearance.textSize = "large"
        tiles.append(title)
        tiles.append(PlayerTile(.artist, x + 1, y + line, w - 5, line))
        tiles.append(PlayerTile(.favorite, x + w - 4, y, 4, line * 2))
        tiles.append(PlayerTile(.timeline, x + 1, y + line * 2, w - 2, top - y - line * 2))
        func row(_ fields: [PlayerField], _ start: Int, _ end: Int) {
            for (i, field) in fields.enumerated() {
                let left = i * w / fields.count
                var tile = PlayerTile(field, x + left, start, (i + 1) * w / fields.count - left, end - start)
                if field == .previous || field == .next { tile.padding = 5 }
                if field == .lyrics { tile.lyricsMode = .sheet }
                tiles.append(tile)
            }
        }
        row([.shuffle, .previous, .toggle, .next, .repeatMode], top, tools)
        row([.playlist, .lyrics, .output, .queue, .more], tools, 40)
        return Self(tiles).skin(keys: .silver, shape: .round)
    }

    /// The Community walnut starter uses the classic mechanism. No changes
    /// are applied to the artwork or controls of an existing saved deck.
    public static func classicRecord(wide: Bool) -> Self {
        let base = deck(wide: wide, preset: .turntable)
        return base.replacing(tiles: base.tiles.map { item in
            var tile = item
            switch tile.field {
            case .artwork:
                tile.artwork.deckDesign = "classic"
                tile.artwork.armDesign = "classic"
                tile.artwork.recordCoverage = "full"
            case .title, .artist: tile.infoStyle = .plain
            case .rating: tile.iconSize = 20
            case .previous, .toggle, .next: tile.buttonStyle = .push
            default: break
            }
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

    public static func deck(wide: Bool, disc: Bool) -> Self {
        deck(wide: wide, preset: disc ? .disc : .portable)
    }

    // 1.8 mediaPresets.ts and grid.ts place editable controls over the hardware.
    // Keep the native starter and record layouts independent of these templates.
    public static func deck(wide: Bool, preset: MediaPreset) -> Self {
        let fitted = !wide && preset != .cassette && preset != .turntable
        let full = preset != .turntable
        let design = preset.design
        let tape = design.style == "cassette", cd = design.style == "cd"
        var art = PlayerTile(.artwork, full || !wide ? 0 : 3, full || !wide ? 0 : 1,
                             full || !wide ? 30 : 13, full ? 40 : (wide ? 21 : 22))
        art.playerFinish = preset.finish
        art.artwork = design
        var tiles = [art]
        func put(_ field: PlayerField, _ x: Int, _ y: Int, _ w: Int, _ h: Int) {
            var tile = PlayerTile(field, x, y, w, h)
            switch field {
            case .toggle, .previous, .next:
                tile.playIcon = field == .toggle
                tile.iconSize = tile.playIcon ? (wide ? 34 : 42) : (wide ? 26 : 28)
                preset.styleTransport(&tile, fitted: fitted)
            case .repeatMode, .shuffle: tile.iconSize = 22
            case .rating: tile.iconSize = 24
            case .volume: tile.rotary = !fitted
            case .timeline:
                if preset == .halo {
                    tile.timeline.seekStyle = .fader
                    tile.appearance.faderOpacity = 0
                } else if preset == .turntable {
                    tile.timeline.seekStyle = .glow
                } else {
                    tile.timeline.seekStyle = preset == .disc ? .lcd : .meter
                    if fitted && cd {
                        tile.timeline.showElapsed = preset == .disc
                        tile.timeline.showDuration = preset == .disc
                    }
                }
            case .title, .artist:
                if preset == .turntable || preset == .disc { tile.infoStyle = .sleeve }
                else { tile.infoStyle = cd ? .label : .engraved }
                if preset == .turntable || (fitted && cd && field == .artist) { tile.appearance.textSize = "small" }
                if fitted && cd && field == .title { tile.appearance.vAlign = "end" }
                if fitted && preset == .halo { tile.align = .end }
            case .elapsed: tile.infoStyle = .display
            default: break
            }
            tiles.append(tile)
        }

        if wide {
            put(.close, 1, 0, 2, 5)
            if !tape {
                put(.title, 1, 22, 13, 3)
                put(.artist, 1, 25, 13, 3)
            }
            put(.favorite, 14, 22, 3, 5)
            put(.timeline, 1, 28, 16, 4)
            put(.repeatMode, 1, 32, 3, 4)
            put(.previous, 4, 32, 3, 4)
            put(.toggle, 7, 32, 4, 4)
            put(.next, 11, 32, 3, 4)
            put(.shuffle, 14, 32, 3, 4)
            put(.lyrics, 1, 36, 4, 4)
            put(.output, 5, 36, 4, 4)
            put(.queue, 9, 36, 4, 4)
            put(.more, 13, 36, 4, 4)
            put(.queuePanel, 18, 1, 11, 38)
            if full { put(.volume, 16, 7, 2, 5) } else { put(.volume, 12, 18, 4, 4) }
            return Self(tiles)
        }

        switch preset {
        case .cassette, .turntable:
            if !tape {
                put(.title, 2, 22, 19, 2)
                put(.artist, 2, 24, 19, 2)
            }
            put(.favorite, 21, 22, 4, 3)
            put(.more, 25, 22, 4, 3)
            put(.timeline, 2, 26, 26, 3)
            put(.rating, 6, 29, 18, 2)
            put(.repeatMode, 0, 31, 6, 5)
            put(.previous, 6, 31, 6, 5)
            put(.toggle, 12, 31, 6, 5)
            put(.next, 18, 31, 6, 5)
            put(.shuffle, 24, 31, 6, 5)
            put(.lyrics, 3, 36, 8, 4)
            put(.output, 11, 36, 8, 4)
            put(.queue, 19, 36, 8, 4)
            if full { put(.volume, 24, 1, 5, 5) } else { put(.volume, 26, 18, 4, 4) }
        case .pocket, .portable, .recorder:
            put(.close, 1, 0, 4, 4)
            put(.favorite, 26, 0, 4, 4)
            put(.toggle, 23, 5, 6, 6)
            put(.previous, 23, 12, 6, 5)
            put(.next, 23, 18, 6, 5)
            put(.queue, 23, 24, 6, 5)
            put(.timeline, 2, 30, 26, 4)
            put(.volume, 2, 35, 9, 4)
            put(.repeatMode, 11, 35, 4, 4)
            put(.shuffle, 15, 35, 4, 4)
            put(.output, 19, 35, 4, 4)
            put(.lyrics, 23, 35, 3, 4)
            put(.more, 26, 35, 4, 4)
        case .studio, .clear:
            put(.close, 1, 0, 4, 4)
            put(.volume, 8, 0, 13, 4)
            put(.output, 25, 0, 4, 4)
            put(.title, 3, 24, 18, 2)
            put(.artist, 3, 26, 18, 2)
            put(.elapsed, 22, 24, 6, 4)
            put(.timeline, 3, 28, 24, 3)
            put(.previous, 3, 31, 7, 6)
            put(.toggle, 11, 31, 8, 6)
            put(.next, 20, 31, 7, 6)
            put(.repeatMode, 2, 37, 4, 3)
            put(.shuffle, 6, 37, 4, 3)
            put(.favorite, 10, 37, 4, 3)
            put(.lyrics, 14, 37, 4, 3)
            put(.queue, 18, 37, 4, 3)
            put(.more, 22, 37, 5, 3)
        case .disc:
            put(.close, 1, 0, 4, 4)
            put(.output, 25, 0, 4, 4)
            put(.more, 25, 4, 4, 4)
            put(.previous, 4, 23, 6, 5)
            put(.toggle, 12, 23, 6, 5)
            put(.next, 20, 23, 6, 5)
            put(.title, 3, 28, 24, 2)
            put(.artist, 3, 30, 24, 2)
            put(.timeline, 3, 32, 24, 3)
            put(.volume, 2, 35, 9, 4)
            put(.repeatMode, 11, 35, 3, 4)
            put(.shuffle, 14, 35, 3, 4)
            put(.lyrics, 17, 35, 3, 4)
            put(.queue, 20, 35, 3, 4)
            put(.favorite, 23, 35, 4, 4)
        case .halo:
            put(.close, 1, 0, 4, 4)
            put(.lyrics, 13, 0, 4, 4)
            put(.queue, 17, 0, 4, 4)
            put(.output, 21, 0, 4, 4)
            put(.more, 25, 0, 4, 4)
            put(.volume, 2, 28, 8, 4)
            put(.title, 11, 28, 17, 2)
            put(.artist, 11, 30, 17, 2)
            put(.timeline, 2, 32, 26, 3)
            put(.shuffle, 1, 35, 5, 5)
            put(.previous, 7, 35, 5, 5)
            put(.toggle, 13, 35, 6, 5)
            put(.next, 20, 35, 5, 5)
            put(.repeatMode, 25, 35, 5, 5)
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
            put(.title, 1, y, focus ? 22 : 21, 2)
            put(.artist, 1, y + 2, focus ? 22 : 21, 2)
            put(.timeline, 1, y + 4, 28, 3)
            if focus {
                put(.more, 23, y, 6, 4)
                put(.previous, 6, 31, 6, 5)
                put(.toggle, 12, 31, 6, 5)
                put(.next, 18, 31, 6, 5)
                put(.lyrics, 0, 36, 15, 4)
                put(.queue, 15, 36, 15, 4)
            } else {
                put(.favorite, 22, y, 4, 4)
                put(.more, 26, y, 4, 4)
                put(.rating, 4, 27, 22, 4)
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

    public static func tabletPortrait() -> Self {
        var tiles = [PlayerTile]()
        func put(_ field: PlayerField, _ x: Int, _ y: Int, _ w: Int, _ h: Int, configure: (inout PlayerTile) -> Void = { _ in }) {
            var tile = PlayerTile(field, x, y, w, h)
            configure(&tile)
            tiles.append(tile)
        }
        put(.artwork, 5, 1, 20, 17)
        put(.title, 2, 19, 26, 3) {
            $0.fontWeight = .bold
            $0.appearance.textSize = "large"
            $0.align = .center
            $0.maxLines = 1
        }
        put(.artist, 2, 22, 26, 2) {
            $0.fontWeight = .medium
            $0.appearance.textSize = "large"
            $0.align = .center
            $0.maxLines = 1
        }
        put(.album, 2, 24, 26, 2) {
            $0.align = .center
            $0.maxLines = 1
        }
        put(.timeline, 2, 26, 26, 4) {
            $0.timeline = TimelineOptions(seekStyle: .waveform, showElapsed: true, showDuration: true)
        }
        put(.shuffle, 2, 31, 4, 4) { $0.iconSize = 22 }
        put(.previous, 7, 30, 4, 6) { $0.iconSize = 30 }
        put(.toggle, 12, 30, 6, 6)
        put(.next, 19, 30, 4, 6) { $0.iconSize = 30 }
        put(.repeatMode, 24, 31, 4, 4) { $0.iconSize = 22 }
        put(.favorite, 2, 36, 5, 4) { $0.iconSize = 22 }
        put(.lyrics, 7, 36, 5, 4) { $0.iconSize = 22 }
        put(.queue, 12, 36, 6, 4) { $0.iconSize = 22 }
        put(.output, 18, 36, 5, 4) { $0.iconSize = 22 }
        put(.more, 23, 36, 5, 4) { $0.iconSize = 22 }
        return Self(tiles, backgroundTreatment: .albumGradient, backdropDim: 0.22, backdropBlur: 0.35)
    }

    public static func tabletLandscape() -> Self {
        var tiles = [PlayerTile]()
        func put(_ field: PlayerField, _ x: Int, _ y: Int, _ w: Int, _ h: Int, configure: (inout PlayerTile) -> Void = { _ in }) {
            var tile = PlayerTile(field, x, y, w, h)
            configure(&tile)
            tiles.append(tile)
        }
        put(.artwork, 1, 1, 12, 24)
        put(.upNext, 1, 26, 12, 13) {
            $0.preview = true
            $0.cornerRadius = 14
            $0.backgroundOpacity = 0.08
        }
        put(.title, 14, 2, 15, 5) {
            $0.fontWeight = .bold
            $0.appearance.textSize = "large"
            $0.align = .start
            $0.appearance.vAlign = "end"
            $0.maxLines = 2
        }
        put(.artist, 14, 7, 15, 4) {
            $0.fontWeight = .medium
            $0.appearance.textSize = "large"
            $0.align = .start
            $0.appearance.vAlign = "center"
            $0.maxLines = 1
        }
        put(.album, 14, 11, 15, 3) {
            $0.align = .start
            $0.appearance.vAlign = "start"
            $0.maxLines = 1
        }
        put(.timeline, 14, 15, 15, 6) {
            $0.timeline = TimelineOptions(seekStyle: .waveform, showElapsed: true, showDuration: true)
        }
        put(.shuffle, 14, 23, 3, 5) { $0.iconSize = 22 }
        put(.previous, 17, 22, 3, 7) { $0.iconSize = 30 }
        put(.toggle, 20, 22, 3, 7)
        put(.next, 23, 22, 3, 7) { $0.iconSize = 30 }
        put(.repeatMode, 26, 23, 3, 5) { $0.iconSize = 22 }
        put(.favorite, 14, 31, 3, 6) { $0.iconSize = 22 }
        put(.lyrics, 17, 31, 3, 6) { $0.iconSize = 22 }
        put(.queue, 20, 31, 3, 6) { $0.iconSize = 22 }
        put(.output, 23, 31, 3, 6) { $0.iconSize = 22 }
        put(.more, 26, 31, 3, 6) { $0.iconSize = 22 }
        return Self(tiles, backgroundTreatment: .albumGradient, backdropDim: 0.22, backdropBlur: 0.35)
    }

    public static func tvStarter() -> Self {
        var tiles = [PlayerTile]()
        func put(_ field: PlayerField, _ x: Int, _ y: Int, _ w: Int, _ h: Int, configure: (inout PlayerTile) -> Void = { _ in }) {
            var tile = PlayerTile(field, x, y, w, h)
            configure(&tile)
            tiles.append(tile)
        }
        put(.artwork, 1, 3, 12, 34)
        put(.title, 14, 4, 15, 5) {
            $0.fontWeight = .bold
            $0.appearance.textSize = "large"
            $0.align = .start
            $0.appearance.vAlign = "end"
            $0.maxLines = 2
        }
        put(.artist, 14, 9, 15, 4) {
            $0.fontWeight = .medium
            $0.appearance.textSize = "large"
            $0.align = .start
            $0.appearance.vAlign = "center"
            $0.maxLines = 1
        }
        put(.album, 14, 13, 15, 3) {
            $0.align = .start
            $0.appearance.vAlign = "start"
            $0.maxLines = 1
        }
        put(.timeline, 14, 17, 15, 5) {
            $0.timeline = TimelineOptions(seekStyle: .standard, showElapsed: true, showDuration: true)
        }
        put(.previous, 14, 23, 5, 7) { $0.iconSize = 36 }
        put(.toggle, 19, 23, 5, 7) { $0.iconSize = 48 }
        put(.next, 24, 23, 5, 7) { $0.iconSize = 36 }
        put(.lyrics, 14, 32, 3, 5) { $0.iconSize = 26 }
        put(.queue, 17, 32, 3, 5) { $0.iconSize = 26 }
        put(.favorite, 20, 32, 3, 5) { $0.iconSize = 26 }
        put(.quality, 23, 32, 3, 5) { $0.iconSize = 24 }
        put(.more, 26, 32, 3, 5) { $0.iconSize = 26 }
        return Self(tiles, backgroundTreatment: .albumGradient, backdropDim: 0.25, backdropBlur: 0.35)
    }

    public static func starter(for target: LayoutTarget, focus: Bool = false) -> Self {
        if focus { return starter(wide: target.wide, focus: true) }
        switch target {
        case .phonePortrait: return starter(wide: false)
        case .phoneLandscape: return starter(wide: true)
        case .tabletPortrait: return tabletPortrait()
        case .tabletLandscape: return tabletLandscape()
        case .tv: return tvStarter()
        }
    }

    /// Resolves a user-saved layout (or its fallback) untouched, or returns the
    /// target-appropriate default preset with the active timeline options merged in.
    public static func defaultGrid(for target: LayoutTarget, grids: [LayoutTarget: PlayerGrid], bar: TimelineOptions) -> Self {
        if let saved = target.resolve(grids) { return saved }
        let grid = starter(for: target)
        guard var tile = grid.item(.timeline) else { return grid }
        var resolved = tile.timeline
        if let seekStyle = bar.seekStyle { resolved.seekStyle = seekStyle }
        if let showElapsed = bar.showElapsed { resolved.showElapsed = showElapsed }
        if let showDuration = bar.showDuration { resolved.showDuration = showDuration }
        if let showRemaining = bar.showRemaining { resolved.showRemaining = showRemaining }
        guard resolved != tile.timeline else { return grid }
        tile.timeline = resolved
        return grid.placing(tile) ?? grid
    }
}

/// Adaptive layout metrics for switching between compact phone navigation,
/// persistent tablet navigation rail/split player, and multi-column grids.
public struct AdaptiveLayoutMetrics: Equatable, Sendable {
    public static let tabletMinimumWidth: Double = 760
    public static let splitMinimumWidth: Double = 1024
    public static let splitMinimumHeight: Double = 600
    public static let expandedSidebarWidth: Double = 220
    public static let compactRailWidth: Double = 72

    public let regularWidth: Bool
    public let width: Double
    public let height: Double
    public let television: Bool

    public init(regularWidth: Bool, width: Double, height: Double, television: Bool = false) {
        self.regularWidth = regularWidth
        self.width = width.isFinite ? max(0, width) : 0
        self.height = height.isFinite ? max(0, height) : 0
        self.television = television
    }

    /// Regular-width non-TV viewports >= 760pt switch from phone bottom tabs to the tablet rail.
    public var isTabletLayout: Bool { !television && regularWidth && width >= Self.tabletMinimumWidth }

    /// Wide landscape tablet viewports (>= 1024pt) show a split right-hand Now Playing / Queue panel.
    public var showsSplitPlayer: Bool {
        isTabletLayout && width >= Self.splitMinimumWidth && height >= Self.splitMinimumHeight && width > height
    }

    /// Sidebar defaults to expanded (220pt) at >= 1024pt and compact (72pt) on narrower tablet viewports.
    public var prefersExpandedSidebar: Bool { isTabletLayout && width >= Self.splitMinimumWidth }

    /// Width of the right-hand split Now Playing / Queue panel.
    public var splitPanelWidth: Double { min(420, max(340, width * 0.34)) }

    /// Target grid columns: 3–5 columns on tablet viewports, 2 on compact/phone viewports.
    public func adaptiveColumns(splitActive: Bool = false, railExpanded: Bool? = nil) -> Int {
        guard isTabletLayout else { return 2 }
        let rail = (railExpanded ?? prefersExpandedSidebar) ? Self.expandedSidebarWidth : Self.compactRailWidth
        let split = splitActive && showsSplitPlayer ? splitPanelWidth : 0
        let available = max(320, width - rail - split)
        if available >= 1000 { return 5 }
        if available >= 780 { return 4 }
        return 3
    }

    public var gridColumns: Int { adaptiveColumns() }
}

public struct GridHistory: Sendable {
    // Selection is editor-only state. Keep it alongside each snapshot so undoing
    // an add, removal or layout change cannot leave the next edit aimed at the wrong tile.
    private struct Snapshot: Sendable {
        let grid: PlayerGrid
        var selectedID: String

        init(_ grid: PlayerGrid, selecting id: String?) {
            self.grid = grid
            selectedID = id.flatMap { grid.item(id: $0)?.id } ?? grid.tiles[0].id
        }
    }

    private var current: Snapshot
    private var past = [Snapshot](), future = [Snapshot]()
    public var grid: PlayerGrid { current.grid }
    package var selectedID: String { current.selectedID }
    public init(_ grid: PlayerGrid) { current = Snapshot(grid, selecting: nil) }

    // Tapping a different part is not a layout edit and must leave Redo available.
    package mutating func select(_ id: String) {
        if grid.item(id: id) != nil { current.selectedID = id }
    }

    public var canUndo: Bool { !past.isEmpty }
    public var canRedo: Bool { !future.isEmpty }
    public mutating func edit(_ next: PlayerGrid) {
        guard next != grid else { return }
        past.append(current)
        if past.count > 40 { past.removeFirst() }
        current = Snapshot(next, selecting: selectedID)
        future.removeAll()
    }
    public mutating func undo() {
        guard let prior = past.popLast() else { return }
        future.append(current)
        current = prior
    }
    public mutating func redo() {
        guard let next = future.popLast() else { return }
        past.append(current)
        current = next
    }
}
