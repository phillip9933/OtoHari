#if os(iOS) || os(tvOS)
import AVFoundation
import CryptoKit
import OtoHariCore

extension OutputDevice {
    static func connected() -> OutputDevice? {
        let session = AVAudioSession.sharedInstance()
        let outputs = session.currentRoute.outputs
        guard !outputs.isEmpty else { return nil }
        let external = outputs.contains { $0.portType == .airPlay }
        let identity = outputs.map { $0.uid.isEmpty ? $0.portType.rawValue + "." + $0.portName : $0.uid }
            .sorted().joined(separator: "\u{0}")
        let key = SHA256.hash(data: Data(identity.utf8)).map { String(format: "%02x", $0) }.joined()
        let rate = session.sampleRate
        let format = external ? "" : audioDescription(nil, rate: (1...1_000_000).contains(rate) ? Int(rate.rounded()) : 0,
                                                      channels: session.outputNumberOfChannels)
        return OutputDevice(key: key, name: outputs.map(\.portName).joined(separator: ", "), format: format, external: external)
    }
}
#endif
