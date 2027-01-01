import Foundation
import CoreFoundation

/// Keep inactive design options when switching mechanisms in a shared player layout.
public struct GridArtwork: Equatable, Sendable {
    // Per-target metadata, excluded from standalone v3 and QR payloads.
    public var deckColor, tapeColor: String?
    public var style: String? {
        didSet {
            if !hasTransport { deckColor = nil }
            if style != "cassette" { tapeColor = nil }
        }
    }
    public var cassette, cd, orientation, mediaLabel, recordCoverage: String?
    public var deckDesign, armDesign, finish: String?
    public var spin, behind: Bool?
    public var rpm: Double?

    public init() {}

    public var valid: Bool {
        (deckColor.map { hasTransport && TileAppearance.validColor($0) } ?? true) &&
        (tapeColor.map { style == "cassette" && TileAppearance.validColor($0) } ?? true) &&
        (finish == nil || ["theme", "graphite", "silver", "walnut", "ivory", "cobalt", "berry"].contains(finish)) &&
        (style == nil || ["cover", "turntable", "cassette", "cd"].contains(style)) &&
        (cassette == nil || ["original", "portable", "deck"].contains(cassette)) &&
        (cd == nil || cd == "clear" || cd == "portable") &&
        (orientation == nil || orientation == "vertical" || orientation == "horizontal") &&
        (mediaLabel == nil || mediaLabel == "artwork" || mediaLabel == "track") &&
        (recordCoverage == nil || recordCoverage == "label" || recordCoverage == "full") &&
        (deckDesign == nil || deckDesign == "classic" || deckDesign == "halo" || deckDesign == "listening-room") &&
        (armDesign == nil || armDesign == "classic" || armDesign == "listening-room") &&
        (rpm.map { (5...45).contains($0) || $0 == 180 } ?? true)
    }

    public var classicWalnut: Bool {
        style == "turntable" && finish == "walnut" && deckDesign == "classic" && recordCoverage != nil
    }

    public var tint: Int? {
        switch finish {
        case "graphite": return 0x414447
        case "silver": return 0xbebeb9
        case "walnut": return 0x87563b
        case "ivory": return 0xf4e5c7
        case "cobalt": return 0x4171a9
        case "berry": return 0xca267a
        default: return nil
        }
    }

    public func mode(_ finish: PlayerFinish?) -> Visualizer {
        switch style {
        case "turntable":
            let color = self.finish ?? finish?.rawValue
            if color == "walnut" { return .walnut }
            return color == "silver" || color == "ivory" ? .ivory : .studio
        case "cassette":
            if cassette == "portable" { return .portable }
            return cassette == "deck" ? .deck : .tape
        case "cd": return cd == "portable" ? .portableCD : .clearCD
        default: return .none
        }
    }

    public var halo: Bool { style == "turntable" && deckDesign == "halo" }
    public var defaultKey: DeckKeyStyle? {
        guard behind == true else { return nil }
        switch style {
        case "turntable": return halo ? .glass : .push
        case "cassette": return .keycap
        case "cd": return cd == "portable" ? .recessed : .deck
        default: return nil
        }
    }
    public var hasTransport: Bool { style == "cd" || style == "cassette" }
    public var trackLabel: Bool { mediaLabel == "track" }
    public var fullRecord: Bool { recordCoverage == "full" }
    public var vertical: Bool { orientation == "vertical" }
    public var speed: RecordSpeed? {
        if spin == false { return .restore("off") }
        return rpm.map(RecordSpeed.layout)
    }

    public func effectiveSpeed(_ device: RecordSpeed) -> RecordSpeed {
        speed ?? (spin == true && device.rpm == 0 ? .normal : device)
    }

    func encode(into row: inout [String: Any]) {
        row["artworkFinish"] = finish
        row["artworkBehind"] = behind
        row["armDesign"] = armDesign
        row["deckDesign"] = deckDesign
        row["artworkStyle"] = style
        row["cdDesign"] = cd
        row["cassetteDesign"] = cassette
        row["mediaOrientation"] = orientation
        row["mediaLabel"] = mediaLabel
        row["recordCoverage"] = recordCoverage
        row["spinArtwork"] = spin
        if rpm == 180 { row["recordSpeed"] = "ludicrous" }
        else { row["recordSpeed"] = rpm }
    }

    static let keys: Set<String> = ["artworkFinish", "artworkBehind", "deckDesign", "armDesign", "artworkStyle", "cdDesign", "cassetteDesign", "mediaOrientation", "spinArtwork", "recordSpeed", "mediaLabel", "recordCoverage"]

    init?(_ row: [String: Any]) {
        self.init()
        for key in Self.keys where row[key] != nil {
            switch key {
            case "recordSpeed":
                if let name = row[key] as? String {
                    switch name {
                    case "lp": rpm = RecordSpeed.normal.rpm
                    case "single": rpm = 45
                    case "ludicrous": rpm = 180
                    default: return nil
                    }
                } else {
                    guard let number = row[key] as? Double, (5...45).contains(number) else { return nil }
                    rpm = number
                }
            case "spinArtwork", "artworkBehind":
                guard let number = row[key] as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { return nil }
                if key == "artworkBehind" { behind = number.boolValue } else { spin = number.boolValue }
            default:
                guard let text = row[key] as? String else { return nil }
                switch key {
                case "artworkFinish": finish = text
                case "armDesign": armDesign = text
                case "deckDesign": deckDesign = text
                case "artworkStyle": style = text == "record" ? "turntable" : text
                case "cdDesign": cd = text
                case "cassetteDesign": cassette = text
                case "mediaLabel": mediaLabel = text
                case "recordCoverage": recordCoverage = text
                case "mediaOrientation": orientation = text
                default: return nil
                }
            }
        }
        if !valid { return nil }
    }
}
