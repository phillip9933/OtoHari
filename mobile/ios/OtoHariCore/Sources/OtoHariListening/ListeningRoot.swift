#if os(tvOS) || os(iOS)
import SwiftUI
#if os(iOS)
import UIKit
#endif
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

/// Rebuild browsing state when switching libraries. The player, queue and Home editor
/// storage stay with the signed-in account.
@MainActor
private struct LibraryHost: View {
    let account: ListeningAccount
    @ObservedObject var prefs: PlaybackPreferences
    @Binding var theme: DeviceTheme
    // Changing offline mode resets library queries. Keep the settings directory
    // and selected tab in the account-scoped host so the switch stays reachable.
    @State private var settings = false
    @State private var settingsTab: SettingsTab = .audio
    @Environment(\.scenePhase) private var phase
    #if os(iOS)
    @Environment(\.colorScheme) private var scheme
    #endif
    let signOut: () -> Void

    private func updateHandoff() {
        account.player.handoff.foreground(phase == .active && !prefs.offlineOnly && prefs.currentConnection != .offline)
    }

    var body: some View {
        Library(account: account, theme: $theme, settings: $settings, settingsTab: $settingsTab, signOut: signOut)
            .id(prefs.offlineOnly)
            .onAppear { updateHandoff() }
            .onChange(of: prefs.currentConnection) { _ in updateHandoff() }
            .onChange(of: prefs.offlineOnly) { _ in updateHandoff() }
            #if os(iOS)
            .onAppear { PhoneLauncher.shared.sync(prefs.theme.phonePalette(dark: scheme == .dark)) }
            .onChange(of: prefs.theme.phonePalette(dark: scheme == .dark)) { PhoneLauncher.shared.sync($0) }
            .task(id: phase == .active && !prefs.offlineOnly) {
                if phase == .active && !prefs.offlineOnly { await PhoneRequestAlerts.shared.foreground(account) }
            }
            .onChange(of: phase) { if $0 == .active { PhoneLauncher.shared.update() } }
            #endif
    }
}

#if os(tvOS)
let television = true
#else
let television = false
#endif

@MainActor
public struct ListeningRoot: View {
    public init() {}
    @ObservedObject private var runtime = ListeningRuntime.shared

    @AppStorage("interface.language") private var overrideCode = ""
    #if os(iOS)
    @AppStorage(NeedleStyleSetting.preference) private var needleStyle = false
    #endif
    @Environment(\.locale) private var locale
    @State private var theme = DeviceTheme.preset(.dark)
    @Environment(\.colorScheme) private var scheme
    @State private var notice: String?
    @Environment(\.scenePhase) private var phase
    @State private var confirmForget = false
    @State private var retry = 0
    @State private var pendingPages: [URL] = []

    public var body: some View {
        let colors = ListeningColors(theme.listeningPalette(dark: scheme == .dark))
        ZStack {
            colors.canvas.ignoresSafeArea()
            if runtime.busy { ProgressView() }
            else if runtime.locked {
                VStack {
                    Text("Couldn’t access saved sign-in. Unlock the device and try again.")
                    if runtime.restoreFailed {
                        Button("Try again") { runtime.restore() }
                    }
                    Button("Forget saved sign-in", role: .destructive) { confirmForget = true }
                        .modalDialog("Forget saved sign-in?", isPresented: $confirmForget) {
                            Button("Forget saved sign-in", role: .destructive) {
                                guard runtime.locked else { return }
                                runtime.forget()
                                if runtime.locked { notice = "Couldn’t clear saved sign-in." }
                            }
                            Button("Cancel", role: .cancel) {}
                        }
                }
            } else if let account = runtime.account {
                LibraryHost(account: account, prefs: account.player.preferences, theme: $theme) { signOut(account) }.id(account.id)
                    #if os(tvOS)
                    .foregroundStyle(colors.text, colors.muted)
                    .tint(colors.accent)
                    #endif
            } else {
                PairDevice(clientID: runtime.clientID, pendingPages: pendingPages, retrySignOut: { retry += 1 }) { account in
                    do { try runtime.paired(account) }
                    catch JournalError.signingOut { notice = "This device session is signing out. Use a new sign-in." }
                    catch { notice = "Couldn’t verify the saved session on this device. Unlock it and try again." }
                }
            }
        }
        .environment(\.listeningColors, colors)
        .environment(\.appLanguage, AppLanguage(rawValue: overrideCode) ??
            AppLanguage.resolve(Locale.preferredLanguages + [locale.identifier]))
        .font(theme.style.map { .system(.body, design: $0.typeface == "serif" ? .serif : .default) })
        // Let tvOS choose contrasting text for focused fields and buttons during pairing.
        #if os(iOS)
        .foregroundStyle(colors.text, colors.muted)
        .tint(colors.accent)
        .toggleStyle(PhoneSwitchStyle())
        .environment(\.needleStyle, needleStyle)
        .layoutColors(fill: colors.action, ink: colors.onAction, raised: colors.phoneRaised, text: colors.text,
                      muted: colors.muted, edge: colors.controlEdge, actionEdge: colors.actionEdge, focus: colors.focus)
        #endif
        .preferredColorScheme(theme == .preset(.system) ? nil : (colors.dark ? .dark : .light))
        .alert("Sign-in", isPresented: Binding(get: { notice != nil }, set: { if !$0 { notice = nil } })) {
            Button("OK") { notice = nil }
        } message: { Text(notice ?? "") }
        // Keep observing even when a full-screen player or editor covers Library.
        .onChange(of: phase) { phase in
            if phase == .active, runtime.restoreFailed { runtime.restore() }
            guard let player = runtime.account?.player else { return }
            player.handoff.foreground(phase == .active)
            if phase != .active { player.preview.close() }
            #if os(tvOS)
            if phase == .background { player.leaveTelevision() }
            if phase == .active { player.enterTelevision() }
            #else
            if phase == .background { player.checkpoint() }
            // ActivityKit can defer a new card if playback began in the background.
            if phase == .active, WidgetActions.shared.showsPlaybackCard {
                WidgetActions.shared.sink?.refreshFeedback()
                player.refreshWidget()
            }
            #endif
        }
        #if os(iOS)
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.protectedDataDidBecomeAvailableNotification)) { _ in
            if runtime.restoreFailed { runtime.restore() }
        }
        #endif
        .task { runtime.restore() }
        .task(id: phase == .active && !runtime.locked ? retry : nil) {
            guard phase == .active, !runtime.locked else { return }
            await retrySignOuts()
        }
    }

    private func retrySignOuts() async {
        var interval: UInt64 = 30
        let client = runtime.clientID
        while !Task.isCancelled {
            do {
                let work = try DeviceVault.pending(client)
                pendingPages = work.compactMap(\.page)
                for item in work {
                    try Task.checkCancellation()
                    do {
                        try await item.revoke()
                        try DeviceVault.complete(item.id, clientID: client)
                    } catch is CancellationError { return }
                      catch { continue } // No confirmation. Retain for the next attempt.
                }
                if work.isEmpty { return }
                pendingPages = try DeviceVault.pending(client).compactMap(\.page)
                if pendingPages.isEmpty { return }
                try await Task.sleep(nanoseconds: interval * 1_000_000_000)
                interval = min(900, interval * 2)
            } catch { return }
        }
    }

    private func signOut(_ account: ListeningAccount) {
        guard account === runtime.account else { return }
        theme = .preset(.dark)
        runtime.forget()
        retry += 1
        if account.remembered && !runtime.locked { return }
        let session = account.session
        Task {
            do { try await session.revoke() }
            catch { notice = "Remove this device in DroppedNeedle Profile → Sessions to finish signing out." }
        }
    }
}
#endif
