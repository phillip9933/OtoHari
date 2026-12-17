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
              let row = prefs.dictionary(forKey: "playback.output." + device.key),
              let enabled = row["enabled"] as? Bool, let bands = row["bands"] as? [Int],
              bands.count == 10, bands.allSatisfy({ (-12...12).contains($0) }) else { return nil }
        return SoundSettings(enabled: enabled, levels: bands)
    }

    func storeCurve(_ state: Equalization) {
        if let output = state.output, let value = state.calibration {
            prefs.set(["enabled": value.enabled, "bands": value.levels] as [String: Any],
                      forKey: "playback.output." + output.key)
        } else {
            storeDefaults(state.defaults)
        }
    }

    private func storeDefaults(_ defaults: SoundSettings) {
        prefs.set(defaults.enabled, forKey: "playback.eq")
        prefs.set(defaults.levels, forKey: "playback.bands")
    }

    func restoring(_ curve: EarlierCurve, to state: Equalization) -> Equalization {
        var next = state
        next.restore(curve)
        guard next != state else { return state }
        if curve.outputKey == nil { storeDefaults(next.defaults) }
        else { storeCurve(next) }
        return next
    }

    func remove(_ output: OutputDevice) { prefs.removeObject(forKey: "playback.output." + output.key) }

    func preset(for owner: String) -> String? { prefs.string(forKey: owner + ".musicPreset") }
    func setPreset(_ preset: String?, for owner: String) { prefs.set(preset, forKey: owner + ".musicPreset") }
}
