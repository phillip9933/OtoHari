#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback
import OtoHariHome

@MainActor
struct EarlierStreamingSettings: View {
    @ObservedObject var prefs: PlaybackPreferences
    let identity: Data
    @State private var reading = false
    @State private var review: EarlierStreaming?
    @State private var message: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if reading {
                Button("Cancel lookup") { reading = false }
            } else if let review {
                choice(review.wifi, cellular: false)
                choice(review.cellular, cellular: true)
                Button("Dismiss review") { self.review = nil }
            } else {
                Button("Review earlier streaming quality") { message = nil; reading = true }
                if let message { Text(message).foregroundStyle(.secondary) }
            }
        }.task(id: reading) {
            guard reading else { return }
            defer { if !Task.isCancelled { reading = false } }
            do {
                let found = try await EarlierPhoneStorage.streaming(identity)
                try Task.checkCancellation()
                guard identity == prefs.earlierScope else { return }
                if (found.wifi != nil && prefs.canImportQuality(cellular: false)) ||
                    (found.cellular != nil && prefs.canImportQuality(cellular: true)) {
                    review = found
                } else { message = "No earlier settings to add for this account." }
            } catch {
                if !Task.isCancelled { message = "Couldn’t read earlier streaming settings." }
            }
        }
    }

    @ViewBuilder private func choice(_ value: StreamQuality?, cellular: Bool) -> some View {
        if let value, prefs.canImportQuality(cellular: cellular) {
            let network = cellular ? "cellular" : "Wi-Fi"
            let label = value.codec == .original ? "Original" : "\(value.codec.rawValue) \(value.kbps) kbps"
            Button("Use \(label) for \(network)") {
                guard identity == prefs.earlierScope, prefs.canImportQuality(cellular: cellular) else { return }
                prefs.set(value, cellular: cellular)
            }
        }
    }
}
#endif
