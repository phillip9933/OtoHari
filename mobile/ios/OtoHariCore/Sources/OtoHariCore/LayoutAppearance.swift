import Foundation
import CoreFoundation

/// Revision metadata is applied only to the selected target after validating the original file.
struct LayoutAppearance: Sendable {
    let deck, tape: String?
    let dial: Bool

    init?(_ row: [String: Any]) {
        guard !row.isEmpty, Set(row.keys).isSubset(of: ["deckColor", "tapeColor", "knobOnly"]) else { return nil }
        for key in ["deckColor", "tapeColor"] where row[key] != nil {
            guard let color = row[key] as? String, TileAppearance.validColor(color) else { return nil }
        }
        if let value = row["knobOnly"] {
            guard let flag = value as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID(), flag.boolValue else { return nil }
        }
        deck = row["deckColor"] as? String
        tape = row["tapeColor"] as? String
        dial = row["knobOnly"] != nil
    }

    func apply(_ grid: PlayerGrid) -> PlayerGrid? {
        var result = grid
        if deck != nil || tape != nil {
            guard var art = result.item(.artwork) else { return nil }
            art.artwork.deckColor = deck
            art.artwork.tapeColor = tape
            guard let next = result.putting(art) else { return nil }
            result = next
        }
        if dial {
            guard var volume = result.item(.volume), volume.rotary == true else { return nil }
            volume.knobOnly = true
            return result.putting(volume)
        }
        return result
    }
}

public extension PlayerGrid {
    var hasDeviceAppearance: Bool {
        let art = item(.artwork)?.artwork
        return art?.deckColor != nil || art?.tapeColor != nil || item(.volume)?.knobOnly == true
    }
}

/// Private persistence envelope. Old saves remain readable and shared v3 files stay strict.
public enum DeviceLayout {
    public static func encode(_ grid: PlayerGrid, compact: Bool = false) throws -> Data {
        let raw: Data
        if compact, let code = PlayerLayoutCode.encode(grid) { raw = Data(code.utf8) }
        else { raw = try grid.encode() }
        guard grid.hasDeviceAppearance else { return raw }
        let art = grid.item(.artwork)?.artwork
        var settings = [String: Any]()
        settings["deckColor"] = art?.deckColor
        settings["tapeColor"] = art?.tapeColor
        if grid.item(.volume)?.knobOnly == true { settings["knobOnly"] = true }
        let envelope: [String: Any] = ["deviceLayout": 1, "payload": String(decoding: raw, as: UTF8.self), "appearance": settings]
        return try JSONSerialization.data(withJSONObject: envelope)
    }

    public static func read(_ data: Data?) -> PlayerGrid? {
        guard let data, data.count <= 140000, let raw = String(data: data, encoding: .utf8) else { return nil }
        if let legacy = PlayerLayoutCode.read(raw) { return legacy }
        guard let row = try? JSONSerialization.jsonObject(with: data) as? [String: Any], row.count == 3,
              row["deviceLayout"] as? Int == 1, let payload = row["payload"] as? String,
              let grid = PlayerLayoutCode.read(payload), let settings = row["appearance"] as? [String: Any]
        else { return nil }
        return LayoutAppearance(settings)?.apply(grid)
    }
}
