import Foundation
import OtoHariCore

public struct OutputDevice: Hashable, Sendable {
    package let key: String
    public let name, format: String
    public let external: Bool
}

/// An AirPlay route can still render through the local player. Change system
/// volume on that route without replacing the listener’s saved attenuation.
public struct OutputVolumePolicy: Equatable, Sendable {
    public let receiver: Bool
    public let playerGain: Bool

    init(output: OutputDevice?, externalPlayback: Bool) {
        receiver = output?.external == true || externalPlayback
        playerGain = !externalPlayback
    }

    func playbackLevel(_ saved: Int) -> Int { playerGain ? saved : 100 }
}

/// The listener preset is independent of hardware calibration and ReplayGain.
/// Combined boosts are shifted down together so the loudest band stays at unity.
public struct Equalization: Equatable, Sendable {
    public private(set) var defaults = SoundSettings()
    public private(set) var output: OutputDevice?
    private(set) var calibration: SoundSettings?
    package private(set) var headphone: HeadphoneEQ?
    public private(set) var music: String?

    public var assigned: Bool { calibration != nil }
    public var curve: SoundSettings {
        var value = calibration ?? defaults
        value.gain = defaults.gain
        return value
    }

    // Route detection and AVPlayer external playback can change independently.
    func signalProcessing(externalPlayback: Bool) -> SoundSettings? {
        externalPlayback || output?.external == true ? nil : effective
    }

    var effective: SoundSettings {
        let base = curve
        guard let preset = SoundSettings.presets.first(where: { $0.name == music }) else { return base }
        guard base.enabled else { return SoundSettings(gain: base.gain, enabled: true, levels: preset.levels) }
        let combined = zip(preset.levels, base.levels).map(+)
        let headroom = max(0, combined.max() ?? 0)
        return SoundSettings(gain: base.gain, enabled: true, levels: combined.map { max(-12, $0 - headroom) })
    }

    mutating func correct(_ expected: OutputDevice, using value: HeadphoneEQ?) -> Bool {
        guard output?.key == expected.key, output?.external == false, !expected.external else { return false }
        headphone = value
        return true
    }

    mutating func route(_ next: OutputDevice?, saved: SoundSettings?, correction: HeadphoneEQ? = nil) {
        headphone = next?.external == false ? correction : nil
        output = next
        calibration = next?.external == false ? saved : nil
    }

    mutating func listener(_ name: String?) {
        music = SoundSettings.presets.first(where: { $0.name == name })?.name
    }

    mutating func assign(_ expected: OutputDevice, enabled: Bool) {
        guard expected.key == output?.key, !expected.external else { return }
        calibration = enabled ? curve : nil
    }

    mutating func edit(_ expected: Equalization, settings: SoundSettings) {
        guard expected.output?.key == output?.key, expected.assigned == assigned, output?.external != true else { return }
        var value = settings
        value.gain = defaults.gain
        if assigned { calibration = value } else { defaults = value }
    }

    mutating func setDefaults(_ curve: SoundSettings) {
        defaults = SoundSettings(gain: defaults.gain, enabled: curve.enabled, levels: curve.levels)
    }

    mutating func replay(_ mode: ReplayGain) { defaults.gain = mode }
}
