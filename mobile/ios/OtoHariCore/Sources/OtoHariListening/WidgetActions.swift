#if os(iOS)
import SwiftUI
import OtoHariPlayback

/// Cold links may arrive before the library view or the restore task exists.
@MainActor
public final class WidgetActions: ObservableObject {
    public static let shared = WidgetActions()
    private static let cardKey = "otohari.compactPlaybackCard"
    private(set) var sink: WidgetSink?
    @Published private(set) var showsPlaybackCard: Bool
    @Published private(set) var pending: UUID?
    @Published private(set) var feedbackPending = false
    private var launch: Task<Void, Never>?

    private init() {
        showsPlaybackCard = UserDefaults.standard.bool(forKey: Self.cardKey)
    }

    public func install(_ sink: WidgetSink) {
        self.sink = sink
        sink.setPlaybackCardEnabled(showsPlaybackCard)
    }

    func setPlaybackCard(_ enabled: Bool, player: LibraryPlayer) {
        showsPlaybackCard = enabled
        UserDefaults.standard.set(enabled, forKey: Self.cardKey)
        sink?.setPlaybackCardEnabled(enabled)
        if enabled { player.refreshWidget() }
    }

    func clear() {
        launch?.cancel()
        launch = nil
        pending = nil
        feedbackPending = false
        sink?.clear()
    }

    public func receive(_ url: URL) {
        launch?.cancel()
        launch = Task {
            guard let sink, let account = await restoredAccount(), let owner = account.model.storageKey,
                  account.player.performWidgetAction(url, owner: owner, sink: sink) else { return }
            pending = account.player.occurrence
        }
    }

    /// Unlike widget links, companion edits never schedule a navigation event.
    public func control(_ edit: @MainActor (LibraryPlayer) async -> Bool) async {
        guard showsPlaybackCard, let account = await restoredAccount(), showsPlaybackCard else { return }
        if await edit(account.player), account === ListeningRuntime.shared.account { feedbackPending = true }
    }

    func takeFeedback() -> Bool {
        guard feedbackPending else { return false }
        feedbackPending = false
        return true
    }

    private func restoredAccount() async -> ListeningAccount? {
        guard !Task.isCancelled, sink != nil else { return nil }
        let runtime = ListeningRuntime.shared
        runtime.restore()
        guard let account = runtime.account, account.remembered else { return nil }
        let expected = account.player.current == nil ? nil : account.player.occurrence
        let player = account.player
        if !player.hasWidget {
            do { _ = try await account.connect() } catch { return nil }
            await player.awaitQueueRestore()
        }
        guard !Task.isCancelled, account === runtime.account, account.model.storageKey != nil,
              expected == nil || expected == player.occurrence else { return nil }
        return account
    }

    func take(_ player: LibraryPlayer) -> Bool {
        guard let pending else { return false }
        self.pending = nil
        return player.current != nil && pending == player.occurrence
    }
}

/// Only show the player on a browsing or playback surface. Leave open editors intact.
@MainActor
struct WidgetActionTarget: View {
    @ObservedObject private var actions = WidgetActions.shared
    @Environment(\.scenePhase) private var phase
    let player: LibraryPlayer
    let changed: () -> Void
    let open: () -> Void

    var body: some View {
        Color.clear.frame(width: 0, height: 0)
            .task(id: phase == .active && actions.feedbackPending) {
                if phase == .active, !Task.isCancelled, actions.takeFeedback() { changed() }
            }
            .task(id: phase == .active ? actions.pending : nil) {
                guard phase == .active, !Task.isCancelled, actions.take(player) else { return }
                open()
            }
    }
}
#endif
