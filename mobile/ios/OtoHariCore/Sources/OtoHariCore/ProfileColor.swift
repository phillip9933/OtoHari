import Foundation

/// A bounded subset of DN's CSS. Only opaque sRGB literals become device colors.
enum ProfileColor {
    private static let decimal = #"^[+-]?(?:[0-9]*\.)?[0-9]+\z"#
    private static let opaque = #"^\+?0*(?:1(?:\.0+)?|100(?:\.0+)?%)\z"#

    static func parse(_ input: String) -> Int? {
        guard (1...128).contains(input.utf8.count),
              input.utf8.allSatisfy({ (32...126).contains($0) || [9, 10, 12, 13].contains($0) }) else { return nil }
        let text = input.lowercased()
        if text.hasPrefix("#") {
            let digits = text.dropFirst()
            guard digits.allSatisfy(\.isHexDigit) else { return nil }
            switch digits.count {
            case 3, 4:
                guard digits.count == 3 || digits.last == "f" else { return nil }
                return Int(digits.prefix(3).map { "\($0)\($0)" }.joined(), radix: 16)
            case 6, 8:
                guard digits.count == 6 || digits.hasSuffix("ff") else { return nil }
                return Int(digits.prefix(6), radix: 16)
            default: return nil
            }
        }
        guard let open = text.firstIndex(of: "("), text.last == ")" else { return nil }
        let model = String(text[..<open])
        guard ["rgb", "rgba", "hsl", "hsla"].contains(model) else { return nil }
        let body = String(text[text.index(after: open)...].dropLast())
        let commas = body.contains(",")
        let parts: [String]
        if commas {
            let items = body.components(separatedBy: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            guard items.count == 3 || (items.count == 4 && isOpaque(items[3])) else { return nil }
            parts = Array(items.prefix(3))
        } else {
            let items = body.components(separatedBy: "/")
            guard items.count == 1 || (items.count == 2 && isOpaque(items[1])) else { return nil }
            parts = items[0].split(whereSeparator: { $0.isWhitespace }).map(String.init)
        }
        guard parts.count == 3 else { return nil }

        func channel(_ fraction: Double) -> Int { Int((min(1, max(0, fraction)) * 255).rounded()) }
        if model.hasPrefix("rgb") {
            // Comma syntax uses one unit for all three channels.
            if commas && parts.contains(where: { $0.hasSuffix("%") != parts[0].hasSuffix("%") }) { return nil }
            var color = 0
            for part in parts {
                let fraction: Double
                if let value = percent(part) { fraction = value }
                else if let value = number(part), (0...255).contains(value) { fraction = value / 255 }
                else { return nil }
                color = (color << 8) | channel(fraction)
            }
            return color
        }
        let angle = parts[0]
        let unit = ["turn", "grad", "deg", "rad"].first { angle.hasSuffix($0) } ?? ""
        let turn: Double
        switch unit {
        case "turn": turn = 1
        case "grad": turn = 400
        case "rad": turn = 2 * .pi
        default: turn = 360
        }
        guard let value = number(String(angle.dropLast(unit.count))),
              let saturation = percent(parts[1]), let lightness = percent(parts[2]) else { return nil }
        let hue = value.truncatingRemainder(dividingBy: turn) / turn * 12
        let chroma = saturation * min(lightness, 1 - lightness)
        func component(_ offset: Double) -> Int {
            let k = (hue + 12 + offset).truncatingRemainder(dividingBy: 12)
            let factor = min(1.0, max(-1.0, min(k - 3, 9 - k)))
            return channel(lightness - chroma * factor)
        }
        return (component(0) << 16) | (component(8) << 8) | component(4)
    }

    private static func isOpaque(_ text: String) -> Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines).range(of: opaque, options: .regularExpression) != nil
    }

    private static func number(_ text: String) -> Double? {
        guard text.range(of: decimal, options: .regularExpression) != nil else { return nil }
        return Double(text)
    }

    private static func percent(_ text: String) -> Double? {
        guard text.last == "%", let value = number(String(text.dropLast())), (0...100).contains(value) else { return nil }
        return value / 100
    }
}
