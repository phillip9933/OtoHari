import Foundation
import LayoutCompression

/// Same offline QR payload as the shipping layout editor.
public enum PlayerLayoutCode {
    private static let prefix = "OTOHARI1:"
    private static let limit = 1200

    public static func encode(_ grid: PlayerGrid) -> String? {
        guard let data = try? grid.encode() else { return nil }
        var output = [UInt8](repeating: 0, count: 900)
        let count = data.withUnsafeBytes { bytes in
            oh_layout_deflate(bytes.bindMemory(to: UInt8.self).baseAddress, bytes.count, &output, 900)
        }
        guard count > 0 else { return nil }
        let value = prefix + Data(output.prefix(count)).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        return value.utf8.count <= limit ? value : nil
    }

    /// Camera scans accept only a single layout code, never arbitrary JSON or an approval URL.
    public static func readScan(_ text: String) -> PlayerGrid? {
        guard text.utf8.count <= limit, text.hasPrefix(prefix) else { return nil }
        return read(text)
    }

    public static func read(_ text: String) -> PlayerGrid? {
        guard text.utf8.count <= 65536 else { return nil }
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard value.hasPrefix(prefix) else { return PlayerGrid.importLayout(Data(text.utf8)) }
        guard value.utf8.count <= limit else { return nil }
        let code = value.dropFirst(prefix.count)
        guard !code.isEmpty, code.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }) else { return nil }
        var encoded = code.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        encoded += String(repeating: "=", count: (4 - encoded.count % 4) % 4)
        guard let data = Data(base64Encoded: encoded) else { return nil }
        var output = [UInt8](repeating: 0, count: 65537)
        let count = data.withUnsafeBytes { bytes in
            oh_layout_inflate(bytes.bindMemory(to: UInt8.self).baseAddress, bytes.count, &output, 65537)
        }
        guard count > 0, count <= 65536, let text = String(bytes: output.prefix(count), encoding: .utf8) else { return nil }
        return PlayerGrid.importLayout(Data(text.utf8))
    }
}
