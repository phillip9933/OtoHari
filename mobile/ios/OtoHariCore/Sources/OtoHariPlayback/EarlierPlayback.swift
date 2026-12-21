import Foundation
import CoreFoundation
import OtoHariCore
#if canImport(CryptoKit)
import CryptoKit
#endif

/// Read only the known keys in the same app sandbox. Never use a credential or a display name for lookup.
enum EarlierPlayback {
    static func number(_ value: Any?) -> NSNumber? {
        guard let n = value as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() else { return nil }
        return n
    }

    static func flag(_ value: Any?) -> Bool? {
        guard let n = value as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() else { return nil }
        return n.boolValue
    }

    static func identity(_ scope: Data, owner: String, digest: (Data) -> String) -> [String]? {
        guard owner == "pins.v1." + digest(scope),
              let pair = try? JSONDecoder().decode([String].self, from: scope),
              pair.count == 2, pair.allSatisfy({ !$0.isEmpty && $0.rangeOfCharacter(from: .controlCharacters) == nil })
        else { return nil }
        return pair
    }

    static func device(_ prefs: UserDefaults) {
        guard !prefs.bool(forKey: "playback.earlierSound.v1") else { return }
        func save(_ value: Any, _ name: String) {
            let key = "playback." + name
            if prefs.object(forKey: key) == nil { prefs.set(value, forKey: key) }
        }
        if let speed = number(prefs.object(forKey: "dn.playback.speed"))?.doubleValue,
           speeds.contains(speed) { save(speed, "speed") }
        if let mode = ReplayGain.allCases.first(where: { $0.rawValue.lowercased() == prefs.string(forKey: "dn.playback.replayGain") }) {
            save(mode.rawValue, "gain")
        }
        if let volume = number(prefs.object(forKey: "dn.playbackVolume"))?.doubleValue,
           (0...1).contains(volume) { save(Int((volume * 100).rounded()), "volumePercent") }
        let stored = prefs.dictionary(forKey: "dn.trackFades.v2")
        let legacy = prefs.object(forKey: "dn.trackFades")
        for name in ["fadeIn", "fadeOut"] {
            if let ms = number(stored?[name + "Ms"] ?? legacy) as? Int, TrackFades.durations.contains(ms) {
                save(ms, name)
            }
        }
        if let smart = flag(stored?["smart"]) {
            let maximum = number(stored?["smartMaxMs"]) as? Int ?? 8000
            let limit = maximum > 0 && SmartFade.choices.contains(maximum) ? maximum : 8000
            if prefs.object(forKey: "playback.smartFadeMs") == nil {
                save(limit, "smartFadeLimitMs")
                save(smart ? limit : 0, "smartFadeMs")
            }
        }
        prefs.set(true, forKey: "playback.earlierSound.v1")
    }

    static let speeds: [Double] = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2]
}

/// The shipping player hashed each [server, listener, track] independently. Resolve only
/// the songs being used. A saved native reset (empty pair) must suppress the older rule.
final class SongFadeStore {
    private let prefs: UserDefaults
    private let key: String
    private let identity: [String]?
    private let digest: (Data) -> String
    private var saved: [String: [Int]]
    private var misses = Set<String>()

    #if canImport(CryptoKit)
    convenience init(_ prefs: UserDefaults, owner: String, scope: Data?) {
        self.init(prefs, owner: owner, scope: scope) { data in
            SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        }
    }
    #endif

    init(_ prefs: UserDefaults, owner: String, scope: Data?, digest: @escaping (Data) -> String) {
        self.prefs = prefs
        self.digest = digest
        key = owner + ".trackFades"
        saved = prefs.dictionary(forKey: key) as? [String: [Int]] ?? [:]
        guard let scope, let pair = EarlierPlayback.identity(scope, owner: owner, digest: digest) else {
            identity = nil
            return
        }

        let autoplay = owner + ".autoplay"
        if prefs.object(forKey: autoplay) == nil {
            let current = prefs.object(forKey: "dn.autoplay.v2." + digest(scope))
            let previous = prefs.object(forKey: "dn.autoplay." + scope.base64EncodedString())
            if let enabled = EarlierPlayback.flag(current ?? previous) { prefs.set(enabled, forKey: autoplay) }
        }
        // A pre-existing native snapshot is authoritative, including deliberately removed overrides.
        let marker = key + ".earlier"
        if prefs.object(forKey: marker) == nil { prefs.set(prefs.object(forKey: key) == nil, forKey: marker) }
        identity = prefs.bool(forKey: marker) ? pair : nil
    }

    private func pair(_ row: [Int]) -> TrackFades? {
        // Match 1.8. The empty array remains a tombstone for a reset.
        if row == [-1] { return TrackFades() }
        guard row.count == 2, row.allSatisfy(TrackFades.durations.contains) else { return nil }
        return TrackFades(row[0], row[1], custom: true)
    }

    var rules: [String: TrackFades] { saved.compactMapValues(pair) }

    func rule(_ id: String) -> TrackFades? {
        if let existing = saved[id] { return pair(existing) }
        guard let identity, !id.isEmpty, id.count <= 256, !misses.contains(id),
              let data = try? JSONEncoder().encode(identity + [id]) else { return nil }
        guard let row = prefs.array(forKey: "dn.songFade." + digest(data)),
              (1...2).contains(row.count), row.allSatisfy({ EarlierPlayback.number($0) != nil }),
              let values = row as? [Int],
              let rule = pair(values) else {
            if misses.count >= 128 { misses.removeAll() }
            misses.insert(id)
            return nil
        }
        // Keep resolved rules available on the next offline launch without retaining the identity.
        save(rule, for: id)
        return rule
    }

    func save(_ rule: TrackFades?, for id: String) {
        if let rule { saved[id] = rule.custom ? [rule.input, rule.output] : [-1] }
        else if prefs.bool(forKey: key + ".earlier") { saved[id] = [] }
        else { saved.removeValue(forKey: id) }
        prefs.set(saved, forKey: key)
    }
}

extension FadeProfile {
    /// Resolve both sides before Smart Fade checks eligibility, even when the incoming song
    /// hasn't been opened in the native player yet.
    func forTransition(_ first: String, _ next: String, earlier: SongFadeStore?) -> Self {
        guard let earlier else { return self }
        var profile = FadeProfile()
        profile.defaults = defaults
        profile.songs[first] = songs[first] ?? earlier.rule(first)
        profile.songs[next] = songs[next] ?? earlier.rule(next)
        return profile
    }
}
