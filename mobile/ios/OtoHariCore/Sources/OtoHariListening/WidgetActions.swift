#if os(iOS)
import SwiftUI
import OtoHariPlayback

/// Cold links may arrive before the library view or the restore task exists.
@MainActor
public final class WidgetActions: ObservableObject {
    public static let shared = WidgetActions()
    private(set) var sink: WidgetSink?
    @Published private(set) var pending: UUID?
    private var launch: Task<Void, Never>?

    private init() {}

    public func install(_ sink: WidgetSink) {
        self.sink = sink
    }

    func clear() {
        launch?.cancel()
        launch = nil
        pending = nil
        sink?.clear()
    }

    public func receive(_ url: URL) {
        guard let sink else { return }
        let runtime = ListeningRuntime.shared
        runtime.restore()
        guard let account = runtime.account, account.remembered else { return }
        let expected = account.player.current == nil ? nil : account.player.occurrence
        launch?.cancel()
        launch = Task { [weak account] in
            guard let account, !Task.isCancelled else { return }
            do { _ = try await account.connect() } catch { return }
            let player = account.player
            await player.awaitQueueRestore()
            guard !Task.isCancelled, account === runtime.account, let owner = account.model.storageKey,
                  expected == nil || expected == player.occurrence,
                  player.performWidgetAction(url, owner: owner, sink: sink) else { return }
            pending = player.occurrence
        }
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
    let open: () -> Void

    var body: some View {
        Color.clear.frame(width: 0, height: 0)
            .task(id: phase == .active ? actions.pending : nil) {
                guard phase == .active, !Task.isCancelled, actions.take(player) else { return }
                open()
            }
    }
}
#endif
