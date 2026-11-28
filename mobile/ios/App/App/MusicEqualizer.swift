import Foundation

/// Device-local music preset. Each listener has a separate selection; output calibration stays independent.
final class MusicEqualizer {
    private let defaults: UserDefaults
    private(set) var owner: String?
    private var preset = ""
    private var bands: [Int] = []
    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    func select(owner next: String?) {
        guard owner != next else { return }
        owner = next
        preset = ""
        bands = []
        guard let next, let saved = defaults.dictionary(forKey: "dn.eq.music." + next),
              let name = saved["preset"] as? String, !name.isEmpty, let levels = saved["levels"] as? [Int],
              Self.valid(levels) else { return }
        preset = name
        bands = levels
    }

    private static func valid(_ levels: [Int]) -> Bool {
        levels.count == 10 && levels.allSatisfy { (-1200...1200).contains($0) }
    }
    var state: [String: String]? { owner.map { ["owner": $0, "preset": preset] } }
    var enabled: Bool { !bands.isEmpty }

    func save(owner expected: String, preset name: String, levels: [Int]) -> Bool {
        guard owner == expected, name.count <= 64, name.isEmpty ? levels.isEmpty : Self.valid(levels) else { return false }
        let key = "dn.eq.music." + expected
        if name.isEmpty { defaults.removeObject(forKey: key) }
        else { defaults.set(["preset": name, "levels": levels] as [String: Any], forKey: key) }
        preset = name
        bands = levels
        return true
    }
    func applying(to output: [Int], enabled: Bool) -> [Int] {
        guard !bands.isEmpty else { return output }
        guard enabled else { return bands }
        let combined = zip(bands, output).map(+)
        let headroom = max(0, combined.max() ?? 0)
        return combined.map { max(-1200, $0 - headroom) }
    }
}
