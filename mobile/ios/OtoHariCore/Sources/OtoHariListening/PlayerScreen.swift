#if os(tvOS) || os(iOS)
import SwiftUI
import UIKit
import OtoHariCore
import OtoHariPlayback

struct ScreenSetting: View {
    @Environment(\.appLanguage) private var language
    @AppStorage("player.keepScreenOn") private var enabled = false

    var body: some View {
        Toggle(isOn: $enabled) {
            VStack(alignment: .leading) {
                Text(language[.screen])
                Text(television ? "During playback in Now Playing and Artwork on this TV." :
                     "While Now Playing is open on this device.").font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

@MainActor
private enum IdleTimer {
    static var state = PlayerIdleTimer()

    static func update(_ id: UUID, hold: Bool) {
        let app = UIApplication.shared
        if let value = state.update(id: id, hold: hold, current: app.isIdleTimerDisabled) {
            app.isIdleTimerDisabled = value
        }
    }
}

struct PlayerScreen: View {
    @ObservedObject var player: LibraryPlayer
    @AppStorage("player.keepScreenOn") private var enabled = false
    @Environment(\.scenePhase) private var phase
    @State private var id = UUID()
    @State private var visible = false

    var body: some View {
        let hold = PlayerIdleTimer.shouldHold(enabled: enabled, active: phase == .active && player.current != nil,
                                              television: television, rendering: player.rendering)
        Color.clear.allowsHitTesting(false).accessibilityHidden(true)
            .onAppear {
                visible = true
                IdleTimer.update(id, hold: hold)
            }
            .onChange(of: hold) { value in
                if visible { IdleTimer.update(id, hold: value) }
            }
            .onDisappear {
                visible = false
                IdleTimer.update(id, hold: false)
            }
    }
}
#endif
