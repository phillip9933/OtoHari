import Foundation

public enum Codec: String, CaseIterable, Sendable { case original = "Original", mp3 = "MP3", opus = "Opus" }

public struct StreamQuality: Equatable, Sendable {
    public static let rates = [64, 96, 128, 160, 192, 256, 320]
    public let codec: Codec
    public let kbps: Int
    public var key: String { "\(codec.rawValue)-\(kbps)" }

    public init(codec: Codec = .original, kbps: Int = 192) {
        self.codec = Self.rates.contains(kbps) ? codec : .original
        self.kbps = Self.rates.contains(kbps) ? kbps : 192
    }

    public init(key: String?) {
        let parts = (key ?? "").components(separatedBy: "-")
        guard parts.count == 2, let codec = Codec(rawValue: parts[0]), let rate = Int(parts[1]) else {
            self.init()
            return
        }
        self.init(codec: codec, kbps: rate)
    }

    func query(opusSupported: Bool) -> [URLQueryItem] {
        guard codec != .original else { return [] }
        let format = codec == .opus && opusSupported ? "opus" : "mp3"
        return [.init(name: "format", value: format), .init(name: "max_bitrate", value: String(kbps))]
    }
}
