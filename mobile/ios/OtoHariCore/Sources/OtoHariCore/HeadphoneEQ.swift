import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Only complete AutoEq fixed-band responses. Keep the original preamp, gains and Q.
package struct HeadphoneEQ: Equatable, Sendable {
    package let model: String
    package let profile: ParametricEQ

    package init?(_ name: String, profile: ParametricEQ) {
        guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, name.utf8.count <= 256,
              name.rangeOfCharacter(from: .controlCharacters) == nil,
              profile.preampDB <= 0, profile.bands.count == SoundSettings.bandFrequencies.count else { return nil }
        for (i, band) in profile.bands.enumerated() {
            guard band.enabled, band.number == i + 1, band.hz == Double(SoundSettings.bandFrequencies[i]) else { return nil }
        }
        model = name
        self.profile = profile
    }
}

package struct HeadphoneModel: Equatable, Sendable {
    package let name: String
    package let source: String
    private let rig: String
    private let key: String

    private static func normalized(_ input: String) -> String {
        input.lowercased().filter { $0.isLetter || $0.isNumber }
    }

    private static func part(_ encoded: Substring) -> String? {
        guard let value = String(encoded).removingPercentEncoding, (1...128).contains(value.count),
              value != ".", value != "..", value.rangeOfCharacter(from: .controlCharacters) == nil,
              !value.contains(where: { "/\\?#%\u{FFFD}".contains($0) }) else { return nil }
        return value
    }

    static func parse(_ text: String) -> [HeadphoneModel] {
        var seen = Set<String>()
        var models: [HeadphoneModel] = []
        for line in text.split(whereSeparator: \.isNewline) {
            guard line.utf8.count <= 768, line.hasPrefix("- ["), line.last == ")",
                  let divider = line.range(of: "](./") else { continue }
            let parts = line[divider.upperBound...].dropLast().split(separator: "/", omittingEmptySubsequences: false)
            guard parts.count == 3, let source = part(parts[0]), let rig = part(parts[1]),
                  let name = part(parts[2]), name == line[..<divider.lowerBound].dropFirst(3),
                  seen.insert(name).inserted else { continue }
            models.append(Self(name: name, source: source, rig: rig, key: normalized(name)))
            if models.count == 12_000 { break }
        }
        return models
    }

    package static func search(_ models: [Self], query: String) -> [Self] {
        let needle = normalized(String(query.prefix(128)))
        guard needle.count >= 2 else { return [] }
        var exact: [Self] = [], suffix: [Self] = [], other: [Self] = []
        for model in models where model.key.contains(needle) {
            if model.key == needle { exact.append(model) }
            else if model.key.hasSuffix(needle) { suffix.append(model) }
            else { other.append(model) }
        }
        return Array((exact + suffix + other).prefix(30))
    }

    package static func catalog() async throws -> [Self] {
        let models = parse(try await fetch(["README.md"], limit: 1_048_576))
        guard !models.isEmpty else { throw URLError(.cannotParseResponse) }
        return models
    }

    package func download() async throws -> HeadphoneEQ {
        let text = try await Self.fetch([source, rig, name, name + " FixedBandEQ.txt"], limit: 16_384)
        guard let curve = try HeadphoneEQ(name, profile: ParametricEQ.importAPO(text)) else {
            throw URLError(.cannotParseResponse)
        }
        return curve
    }

    // No listener identity, audio route, or search terms leave the device.
    private static func fetch(_ path: [String], limit: Int) async throws -> String {
        guard var url = URL(string: "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/") else {
            throw URLError(.badURL)
        }
        for part in path { url.appendPathComponent(part, isDirectory: false) }
        let config = URLSessionConfiguration.ephemeral
        config.urlCredentialStorage = nil
        config.httpCookieStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForResource = 15
        let reader = BoundedReplies()
        let session = URLSession(configuration: config, delegate: reader, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (data, response) = try await reader.fetch(URLRequest(url: url), in: session, limit: limit)
        guard (response as? HTTPURLResponse)?.statusCode == 200, let text = String(data: data, encoding: .utf8) else {
            throw URLError(.badServerResponse)
        }
        return text
    }
}
