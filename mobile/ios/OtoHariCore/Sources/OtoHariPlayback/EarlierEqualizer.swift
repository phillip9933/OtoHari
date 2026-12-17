import Foundation
import OtoHariCore

/// Read-only until the listener reviews each choice. Never write to a 1.8 key.
public struct EarlierEqualizer: Sendable {
    public let music: String?
    public let defaults, output: EarlierCurve?

    static func preset(_ prefs: UserDefaults, owner: String, scope: Data?, digest: (Data) -> String) -> String? {
        guard let scope, let identity = EarlierPlayback.identity(scope, owner: owner, digest: digest) else { return nil }
        let id = digest(Data(identity.joined(separator: "\u{0}").utf8))
        guard let row = prefs.dictionary(forKey: "dn.eq.music." + id),
              let name = row["preset"] as? String,
              let preset = SoundSettings.presets.first(where: { $0.name == name }),
              let levels = bands(row), levels == preset.levels.map({ $0 * 100 }) else { return nil }
        return name
    }

    private static func bands(_ row: [String: Any]) -> [Int]? {
        guard let values = row["levels"] as? [Any], values.count == SoundSettings.bands.count else { return nil }
        var result: [Int] = []
        for value in values {
            guard let number = EarlierPlayback.number(value), let gain = number as? Int,
                  (-1200...1200).contains(gain) else { return nil }
            result.append(gain)
        }
        return result
    }

    static func read(_ prefs: UserDefaults, music: String?, device: OutputDevice?) -> Self? {
        guard device?.external != true else { return nil }
        func curve(_ key: String, output: String?) -> EarlierCurve? {
            guard let row = prefs.dictionary(forKey: key), let enabled = EarlierPlayback.flag(row["enabled"]),
                  let values = bands(row) else { return nil }
            let settings = SoundSettings(enabled: enabled, levels: values.map { Int((Double($0) / 100).rounded()) })
            return EarlierCurve(settings: settings, rounded: values.contains { $0 % 100 != 0 }, outputKey: output)
        }
        let defaults = curve("dn.eq.global", output: nil)
        // Both players hash the AVAudioSession port UID, never the friendly name.
        let output = device.flatMap { curve("dn.eq.route." + $0.key, output: $0.key) }
        guard music != nil || defaults != nil || output != nil else { return nil }
        return Self(music: music, defaults: defaults, output: output)
    }
}

public struct EarlierCurve: Equatable, Sendable {
    public let settings: SoundSettings
    public let rounded: Bool
    let outputKey: String?
}
