import Foundation
import OtoHariCore

/// Output calibration is local to this device. Only the music preset follows the listener.
struct EqualizerStore {
    let prefs: UserDefaults

    func load() -> Equalization {
        let gain = ReplayGain(rawValue: prefs.string(forKey: "playback.gain") ?? "") ?? .off
        let initial = SoundSettings(gain: gain, enabled: prefs.bool(forKey: "playback.eq"),
                                    levels: prefs.array(forKey: "playback.bands") as? [Int] ?? [])
        var state = Equalization()
        state.edit(state, settings: initial)
        state.replay(gain)
        return state
    }

    func saved(_ device: OutputDevice?) -> SoundSettings? {
        guard let device, !device.external,
              let row = prefs.dictionary(forKey: "playback.output." + device.key) else { return nil }
        return Self.decode(row)
    }

    private static func decode(_ row: [String: Any]) -> SoundSettings? {
        guard let enabled = row["enabled"] as? Bool, let bands = row["bands"] as? [Int],
              bands.count == 10, bands.allSatisfy({ (-12...12).contains($0) }) else { return nil }
        return SoundSettings(enabled: enabled, levels: bands)
    }

    func storeCurve(_ state: Equalization) {
        if let output = state.output, let value = state.calibration {
            let key = "playback.output." + output.key
            var entry = prefs.dictionary(forKey: key) ?? [:]
            entry["enabled"] = value.enabled
            entry["bands"] = value.levels
            prefs.set(entry, forKey: key)
        } else {
            storeDefaults(state.defaults)
        }
    }

    private func storeDefaults(_ defaults: SoundSettings) {
        prefs.set(defaults.enabled, forKey: "playback.eq")
        prefs.set(defaults.levels, forKey: "playback.bands")
    }

    func remove(_ output: OutputDevice) { prefs.removeObject(forKey: "playback.output." + output.key) }

    func correction(_ id: String, owner: String?) -> HeadphoneEQ? {
        guard let owner, let item = prefs.dictionary(forKey: owner + ".headphone." + id),
              let model = item["model"] as? String, let text = item["apo"] as? String,
              let profile = try? ParametricEQ.importAPO(text) else { return nil }
        return HeadphoneEQ(model, profile: profile)
    }

    func setCorrection(_ value: HeadphoneEQ?, id: String, owner: String?) {
        guard let owner else { return }
        let key = owner + ".headphone." + id
        if let value { prefs.set(["model": value.model, "apo": value.profile.exportAPO()], forKey: key) }
        else { prefs.removeObject(forKey: key) }
    }

    // Only enumerate local preferences when entering or refreshing the output picker.
    func profiles(_ state: Equalization, owner: String?) -> [OutputProfile] {
        let prefix = "playback.output."
        let named = owner.map { $0 + ".outputPreset." }
        let filters = owner.map { $0 + ".headphone." }
        var ids = Set<String>()
        for key in prefs.dictionaryRepresentation().keys {
            for base in [prefix, named, filters].compactMap({ $0 }) where key.hasPrefix(base) {
                let id = String(key.dropFirst(base.count))
                if !id.isEmpty && id.utf8.count <= 100 && id.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" }) {
                    ids.insert(id)
                }
            }
        }
        let rows = ids.compactMap { id -> OutputProfile? in
            let key = id.hasPrefix("preset-") ? named : prefix
            guard let key else { return nil }
            let entry = prefs.dictionary(forKey: key + id) ?? [:]
            let alias = entry["alias"] as? String ?? ""
            let filter = correction(id, owner: owner)
            let curve = Self.decode(entry)
            guard curve != nil || filter != nil || !alias.isEmpty else { return nil }
            return OutputProfile(id: id, alias: alias, curve: curve, correction: filter, saved: true)
        }
        var list = [OutputProfile(id: "", curve: state.defaults)]
        if let active = state.output, !active.external {
            list.append(rows.first { $0.id == active.key } ?? OutputProfile(id: active.key))
        }
        list += rows.filter { $0.id != state.output?.key || state.output?.external == true }.sorted {
            if $0.preset != $1.preset { return !$0.preset }
            return $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending
        }
        return list
    }

    // Save to the identity captured when opening the sheet, even after a route change.
    func save(_ row: OutputProfile, owner: String?, state: inout Equalization) {
        if row.shared {
            guard let value = row.curve else { return }
            storeDefaults(value)
            state.setDefaults(value)
            return
        }
        if row.preset && owner == nil { return }
        let key = (row.preset ? (owner ?? "") + ".outputPreset." : "playback.output.") + row.id
        var entry = [String: Any]()
        let name = String(row.alias.trimmingCharacters(in: .whitespacesAndNewlines).prefix(48))
        if !name.isEmpty { entry["alias"] = name }
        if let value = row.curve { entry["enabled"] = value.enabled; entry["bands"] = value.levels }
        if entry.isEmpty { prefs.removeObject(forKey: key) }
        else { prefs.set(entry, forKey: key) }
        setCorrection(row.correction, id: row.id, owner: owner)
        if let device = state.output, device.key == row.id, !device.external {
            state.route(device, saved: saved(device), correction: row.correction)
        }
    }

    func preset(for owner: String) -> String? { prefs.string(forKey: owner + ".musicPreset") }
    func setPreset(_ preset: String?, for owner: String) { prefs.set(preset, forKey: owner + ".musicPreset") }
}

/// Local curve, never a raw port name or address. Presets are independent listener-owned copies.
package struct OutputProfile: Identifiable, Equatable, Sendable {
    package let id: String
    package var alias = ""
    package var curve: SoundSettings?
    package var correction: HeadphoneEQ?
    package var saved = false
    package var shared: Bool { id.isEmpty }
    package var preset: Bool { id.hasPrefix("preset-") }
    package var title: String {
        if shared { return "Shared default" }
        if !alias.isEmpty { return alias }
        if preset { return "New profile" }
        return correction?.model ?? "Output " + id.suffix(4).uppercased()
    }
    package static func create() -> Self { Self(id: "preset-" + UUID().uuidString, curve: SoundSettings(enabled: true)) }
    package var removed: Self { Self(id: id) }
}
